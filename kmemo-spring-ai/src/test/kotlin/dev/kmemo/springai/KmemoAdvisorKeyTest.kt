package dev.kmemo.springai

import dev.kmemo.Embedder
import dev.kmemo.SemanticCache
import dev.kmemo.TokenPrices
import org.junit.jupiter.api.Timeout
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.chat.client.ChatClientRequest
import org.springframework.ai.chat.client.ChatClientResponse
import org.springframework.ai.chat.client.advisor.api.CallAdvisor
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain
import org.springframework.ai.chat.memory.ChatMemory
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.messages.ToolResponseMessage
import org.springframework.ai.chat.messages.UserMessage
import org.springframework.ai.chat.metadata.ChatGenerationMetadata
import org.springframework.ai.chat.metadata.ChatResponseMetadata
import org.springframework.ai.chat.metadata.DefaultUsage
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.model.Generation
import org.springframework.ai.chat.prompt.ChatOptions
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.model.tool.ToolCallingChatOptions
import org.springframework.ai.tool.function.FunctionToolCallback
import org.springframework.core.io.ByteArrayResource
import org.springframework.util.MimeTypeUtils
import tools.jackson.databind.node.JsonNodeFactory
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What a cached answer may be reused for, checked through a real `ChatClient`.
 *
 * Only the model at the end of the chain is a stand-in: the request, its options, the output format and
 * the tool loop are the ones Spring AI builds, because that is where a key loses something.
 */
class KmemoAdvisorKeyTest {

    /** Bag of words: the longer the text two prompts share, the closer they score, as in a real model. */
    private val embedder = Embedder { text ->
        val vector = FloatArray(512)
        val tokens = text.lowercase().split(Regex("\\W+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) vector[0] = 1.0f
        for (token in tokens) vector[Math.floorMod(token.hashCode(), 512)] += 1.0f
        vector
    }

    private val cache = SemanticCache(embedder)

    @Test
    fun `an answer from one model is not served to a caller of another`() {
        val small = client(model("gpt-4o-mini") { "from mini" })
        val large = client(model("gpt-4o") { "from 4o" })

        assertEquals("from mini", small.ask("What is the capital of France?"))
        assertEquals("from 4o", large.ask("What is the capital of France?"))
    }

    @Test
    fun `two questions under one long system prompt are two questions`() {
        val client = client(model { prompt -> "about: ${prompt.userMessage.text}" })

        client.prompt().system(SUPPORT_DESK).user("How do I reset my password?").call().content()
        val second = client.prompt().system(SUPPORT_DESK).user("What is your refund policy?").call().content()

        assertEquals("about: What is your refund policy?", second)
    }

    @Test
    fun `the same question under another system prompt is answered again`() {
        val client = client(model { prompt -> prompt.systemMessage.text })

        client.prompt().system("Answer in English.").user("What is the capital of France?").call().content()
        val second =
            client.prompt().system("Answer in Italian.").user("What is the capital of France?").call().content()

        assertEquals("Answer in Italian.", second)
    }

    @Test
    fun `the next question of a conversation is not answered with the previous answer`() {
        val client = client(model { prompt -> "about: ${prompt.userMessage.text}" })
        val history = listOf(
            UserMessage(SUPPORT_DESK),
            AssistantMessage("Hello, how can I help you with your order today?"),
        )

        client.prompt().messages(history).user("How do I reset my password?").call().content()
        val second = client.prompt().messages(history).user("What is your refund policy?").call().content()

        assertEquals("about: What is your refund policy?", second)
    }

    @Test
    fun `the same question about another image is answered again`() {
        val client = client(model { prompt -> "image of ${prompt.userMessage.media.single().dataAsByteArray.size}" })
        fun ask(bytes: ByteArray) = client.prompt()
            .user { it.text("What is in this picture?").media(MimeTypeUtils.IMAGE_PNG, ByteArrayResource(bytes)) }
            .call().content()

        assertEquals("image of 1", ask(ByteArray(1)))
        assertEquals("image of 2", ask(ByteArray(2)))
    }

    @Test
    fun `prose is not served to a caller who asked for an object`() {
        val client = client(
            model { prompt ->
                if ("JSON" in prompt.contents) """{"city":"Paris"}""" else "The capital is Paris."
            },
        )

        client.ask("What is the capital of France?")
        val entity = client.prompt().user("What is the capital of France?").call().entity(Capital::class.java)

        assertEquals("Paris", entity?.city)
    }

    @Test
    fun `an answer that needed a tool is asked for again`() {
        var temperature = 20
        // Named, because a bare lambda also fits the overload whose tool returns nothing.
        val read = Function<City, String> { "${++temperature} degrees" }
        val weather = FunctionToolCallback.builder("weather", read)
            .description("Current weather").inputType(City::class.java).build()
        val model = ScriptedModel(
            options = ToolCallingChatOptions.builder().model("gpt-4o").build(),
            finishReason = { "STOP" },
            answer = { prompt ->
                val result = prompt.instructions.filterIsInstance<ToolResponseMessage>().lastOrNull()
                if (result == null) {
                    AssistantMessage.builder().content("Let me check.")
                        .toolCalls(listOf(AssistantMessage.ToolCall("1", "function", "weather", """{"name":"Rome"}""")))
                        .build()
                } else {
                    AssistantMessage(result.responses.single().responseData())
                }
            },
        )
        val client = client(model)
        fun ask() = client.prompt().user("What is the weather in Rome?").tools(weather).call().content()

        assertEquals("21 degrees", ask())
        assertEquals("22 degrees", ask())
    }

    @Test
    fun `an answer cut off at the token limit is not kept`() {
        var calls = 0
        val client = client(
            model(finishReason = { if (calls == 1) "LENGTH" else "STOP" }) { "answer ${++calls}" },
        )

        client.ask("Tell me about Paris")

        assertEquals("answer 2", client.ask("Tell me about Paris"))
    }

    private fun askWith(options: ChatOptions, answer: String): String? =
        KmemoAdvisor(cache).adviseCall(
            ChatClientRequest(Prompt(UserMessage("What is the capital of France?"), options), emptyMap()),
            OneCall { ChatResponse(listOf(Generation(AssistantMessage(answer)))) },
        ).chatResponse()?.result?.output?.text

    @Test
    fun `an option only one provider has separates answers too`() {
        assertEquals("quick", askWith(ProviderOptions(effort = "low"), "quick"))
        assertEquals("careful", askWith(ProviderOptions(effort = "high"), "careful"))
        assertEquals("quick", askWith(ProviderOptions(effort = "low"), "unreachable"))
    }

    @Test
    fun `who is asking and with which key does not separate answers`() {
        askWith(ProviderOptions(user = "alice", apiKey = "key-1"), "Paris")

        assertEquals("Paris", askWith(ProviderOptions(user = "bob", apiKey = "key-2"), "unreachable"))
    }

    @Test
    fun `a setting that cannot be read is told apart from any other`() {
        val count = Function<String, Int> { it.length }
        askWith(ProviderOptions(measure = count), "Paris")

        assertEquals("Paris", askWith(ProviderOptions(measure = count), "unreachable"))
        assertEquals("Lyon", askWith(ProviderOptions(measure = Function { it.length * 2 }), "Lyon"))
    }

    @Test
    fun `an answer given with the same tool at hand is reused`() {
        var calls = 0
        val model = ScriptedModel(ToolCallingChatOptions.builder().model("gpt-4o").build(), { "STOP" }) {
            AssistantMessage("answer ${++calls}")
        }
        fun ask(description: String): String? {
            val tool = FunctionToolCallback.builder("weather", Function<City, String> { "sunny" })
                .description(description).inputType(City::class.java).build()
            return client(model).prompt().user("What is the capital of France?").tools(tool).call().content()
        }

        assertEquals("answer 1", ask("Current weather"))
        assertEquals("answer 1", ask("Current weather"))
        assertEquals("answer 2", ask("Weather of the last ten years"))
    }

    /** A filter for a tenant's documents reaches the retrieval advisor this way, and nowhere else. */
    @Test
    fun `what an application tells another advisor separates answers`() {
        var calls = 0
        val client = client(model { "answer ${++calls}" })
        fun ask(filter: String, conversation: String) = client.prompt().user("What does the contract say?")
            .advisors { it.param("qa_filter_expression", filter).param(ChatMemory.CONVERSATION_ID, conversation) }
            .call().content()

        assertEquals("answer 1", ask("tenant == 'acme'", conversation = "1"))
        assertEquals("answer 2", ask("tenant == 'globex'", conversation = "2"))
        assertEquals("answer 1", ask("tenant == 'acme'", conversation = "3"))
    }

    @Test
    fun `an answer that says it is ready to call a tool is not kept`() {
        val asks = AssistantMessage.builder().content("Let me check.")
            .toolCalls(listOf(AssistantMessage.ToolCall("1", "function", "weather", "{}"))).build()
        var calls = 0
        val advisor = KmemoAdvisor(cache)
        val request = ChatClientRequest(Prompt(UserMessage("What is the weather in Rome?")), emptyMap())
        val chain = OneCall { calls++; ChatResponse(listOf(Generation(asks))) }

        advisor.adviseCall(request, chain)
        val second = advisor.adviseCall(request, chain)

        assertEquals(2, calls)
        assertEquals(true, second.chatResponse()?.hasToolCalls())
    }

    @Test
    fun `a hit says which model answered and that it cost nothing`() {
        val finished = ChatGenerationMetadata.builder().finishReason("end_turn").build()
        val answered = ChatResponse(
            listOf(Generation(AssistantMessage("Paris"), finished)),
            ChatResponseMetadata.builder().model("gpt-4o-2024-08-06").usage(DefaultUsage(12, 3)).build(),
        )
        val priced = SemanticCache(embedder, prices = mapOf("default" to TokenPrices("USD", 0.5, 1.0)))
        val advisor = KmemoAdvisor(priced)
        val request = ChatClientRequest(Prompt(UserMessage("What is the capital of France?")), emptyMap())
        advisor.adviseCall(request, OneCall { answered })

        val hit = advisor.adviseCall(request, OneCall { error("must not be called") }).chatResponse()

        assertEquals("Paris", hit?.result?.output?.text)
        assertEquals("end_turn", hit?.result?.metadata?.finishReason)
        assertEquals("gpt-4o-2024-08-06", hit?.metadata?.model)
        assertEquals(0, hit?.metadata?.usage?.totalTokens)
        assertEquals(12 * 0.5 + 3 * 1.0, priced.stats().savings.getValue("default").amount)
    }

    @Test
    fun `a miss embeds the question once`() {
        var embedded = 0
        val counting = Embedder { embedded++; embedder.embed(it) }
        val advisor = KmemoAdvisor(SemanticCache(counting))
        val client = ChatClient.builder(model { "Paris" }).defaultAdvisors(advisor).build()

        client.ask("What is the capital of France?")

        assertEquals(1, embedded)
    }

    /** The inner advisor would otherwise wait for the answer the outer one is waiting for. */
    @Test
    @Timeout(20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `two advisors on one cache do not wait for each other`() {
        val client = ChatClient.builder(model { "Paris" })
            .defaultAdvisors(KmemoAdvisor(cache), KmemoAdvisor(cache, order = 1)).build()

        assertEquals("Paris", client.ask("What is the capital of France?"))
    }

    @Test
    fun `a context of your own can leave out what changes on every call`() {
        var calls = 0
        val clock = Regex("It is \\d+\\.")
        val advisor = KmemoAdvisor(cache, context = { request ->
            KmemoAdvisor.contextOf(request)?.map { it.replace(clock, "") }
        })
        val client = ChatClient.builder(model { "answer ${++calls}" }).defaultAdvisors(advisor).build()
        fun ask(second: Int) =
            client.prompt().system("Be brief. It is $second.").user("What is the capital of France?").call().content()

        assertEquals("answer 1", ask(1))
        assertEquals("answer 1", ask(2))
    }

    @Test
    fun `a context of your own can refuse to cache`() {
        var calls = 0
        val advisor = KmemoAdvisor(cache, context = { null })
        val client = ChatClient.builder(model { "answer ${++calls}" }).defaultAdvisors(advisor).build()

        client.ask("What is the capital of France?")

        assertEquals("answer 2", client.ask("What is the capital of France?"))
    }

    @Test
    fun `the scope still says who shares answers`() {
        var calls = 0
        fun clientFor(scope: String) = ChatClient.builder(model { "answer ${++calls}" })
            .defaultAdvisors(KmemoAdvisor(cache, scope = { scope })).build()

        assertEquals("answer 1", clientFor("support").ask("What is the capital of France?"))
        assertEquals("answer 2", clientFor("sales").ask("What is the capital of France?"))
        assertEquals("answer 1", clientFor("support").ask("What is the capital of France?"))
    }

    /** Every way of naming the scope that compiled in 2.4. A parameter added in the wrong place breaks one. */
    @Test
    fun `the scope can be given the ways it always could`() {
        var calls = 0
        val model = model { "answer ${++calls}" }
        fun ask(advisor: KmemoAdvisor) =
            ChatClient.builder(model).defaultAdvisors(advisor).build().ask("What is the capital of France?")

        assertEquals("answer 1", ask(KmemoAdvisor(cache) { "support" }))
        assertEquals("answer 1", ask(KmemoAdvisor(cache, 0, { "support" })))
        assertEquals("answer 1", ask(KmemoAdvisor(cache, scope = { "support" })))
        assertEquals("answer 2", ask(KmemoAdvisor(cache)))
    }

    // --- What the values in a request are told apart by ---------------------------------------------

    /** `toString` is written for a log, which is where a secret or a long text gets left out. */
    @Test
    fun `a value is not taken at its own word`() {
        assertEquals("answer 1", askAbout(Redacted("reports", key = "a")))
        assertEquals("answer 2", askAbout(Redacted("reports", key = "b")))
        assertEquals("answer 1", askAbout(Redacted("reports", key = "a")))
    }

    /** A JSON object can be iterated and gives its values, so its keys are easy to lose. */
    @Test
    fun `two JSON objects with the same values are two values`() {
        val json = JsonNodeFactory.instance
        assertEquals("answer 1", askAbout(json.objectNode().put("region", "eu")))
        assertEquals("answer 2", askAbout(json.objectNode().put("language", "eu")))
        assertEquals("answer 3", askAbout(json.objectNode().put("region", "us")))
    }

    @Test
    fun `a value that contains itself can be compared`() {
        assertEquals("answer 1", askAbout(Path.of("contracts")))
        assertEquals("answer 2", askAbout(Path.of("invoices")))
        assertEquals("answer 3", askAbout(Folder("contracts").apply { parent = this }))
        assertEquals("answer 4", askAbout(Folder("invoices").apply { parent = this }))
        assertEquals("answer 3", askAbout(Folder("contracts").apply { parent = this }))
    }

    /** The other direction: being careful must not cost the hits an equal value has earned. */
    @Test
    fun `an equal value built again is the same value`() {
        fun value() = Search(Region.EU, listOf("a", "b"), mapOf("depth" to 2), Duration.ofDays(30), Redacted("r", "k"))

        assertEquals("answer 1", askAbout(value()))
        assertEquals("answer 1", askAbout(value()))
        assertEquals("answer 2", askAbout(value().copy(region = Region.US)))
        assertEquals("answer 3", askAbout(value().copy(age = Duration.ofDays(31))))
    }

    /** A service handed to a tool is what it is, however much it has counted since. */
    @Test
    fun `an object that shows nothing of itself is the same as long as it is that object`() {
        val service = Service()

        assertEquals("answer 1", askAbout(service))
        service.use()
        assertEquals("answer 1", askAbout(service))
        assertEquals("answer 2", askAbout(Service()))
    }

    @Test
    fun `an object that was changed is another value`() {
        val folder = Folder("contracts")

        assertEquals("answer 1", askAbout(folder))
        folder.name = "invoices"
        assertEquals("answer 2", askAbout(folder))
    }

    @Test
    fun `a request too large to compare is not cached`() {
        val huge = List(200_000) { listOf(it) }

        assertEquals("answer 1", askAbout(huge))
        assertEquals("answer 2", askAbout(huge))
    }

    private data class Redacted(val name: String, private val key: String) {
        override fun toString(): String = "Redacted($name)"
    }

    private enum class Region { EU, US }

    private data class Search(
        val region: Region,
        val sources: List<String>,
        val limits: Map<String, Int>,
        val age: Duration,
        val redacted: Redacted,
    )

    private class Folder(var name: String) {
        var parent: Folder? = null
    }

    private class Service {
        private val used = AtomicInteger()
        fun use() = used.incrementAndGet()
    }

    private var asked = 0
    private val listening = client(model { "answer ${++asked}" })

    private fun askAbout(value: Any): String? = listening.prompt().user("What does the contract say?")
        .advisors { it.param("filter", value) }.call().content()

    /** The end of a chain, for a test that has to hand the advisor one exact response. */
    private class OneCall(private val answer: () -> ChatResponse) : CallAdvisorChain {
        override fun nextCall(request: ChatClientRequest): ChatClientResponse =
            ChatClientResponse.builder().chatResponse(answer()).context(emptyMap<String, Any>()).build()

        override fun getCallAdvisors(): List<CallAdvisor> = emptyList()
        override fun copy(after: CallAdvisor): CallAdvisorChain = this
    }

    /**
     * Options the way a provider writes them: the common ones, some of its own, a nested object with no
     * `toString`, and settings that are about the caller rather than the answer.
     */
    class ProviderOptions(
        private val effort: String = "low",
        private val user: String? = null,
        private val apiKey: String? = null,
        private val measure: Function<String, Int>? = null,
    ) : ChatOptions by ChatOptions.builder().model("gpt-4o").build() {
        fun getReasoning(): Reasoning = Reasoning(effort)
        fun getUser(): String? = user
        fun getApiKey(): String? = apiKey
        fun getMeasure(): Function<String, Int>? = measure
        class Reasoning(private val effort: String) {
            fun getEffort(): String = effort
        }
    }

    private fun client(model: ChatModel): ChatClient =
        ChatClient.builder(model).defaultAdvisors(KmemoAdvisor(cache)).build()

    private fun ChatClient.ask(question: String): String? = prompt().user(question).call().content()

    class City {
        var name: String? = null
    }

    class Capital {
        var city: String? = null
    }

    /** A model that answers from a function of the prompt it was really sent. */
    private class ScriptedModel(
        private val options: ChatOptions,
        private val finishReason: () -> String,
        private val answer: (Prompt) -> AssistantMessage,
    ) : ChatModel {

        override fun getOptions(): ChatOptions = options

        override fun call(prompt: Prompt): ChatResponse {
            val message = answer(prompt)
            val metadata = ChatGenerationMetadata.builder().finishReason(finishReason()).build()
            return ChatResponse(listOf(Generation(message, metadata)))
        }
    }

    private fun model(name: String = "gpt-4o", finishReason: () -> String = { "STOP" }, text: (Prompt) -> String?) =
        ScriptedModel(ChatOptions.builder().model(name).build(), finishReason) { AssistantMessage(text(it)) }

    private companion object {
        const val SUPPORT_DESK =
            "You are the support assistant of an online shop that sells outdoor clothing. Answer in a friendly " +
                "and professional tone, and keep every answer under one hundred words. Never promise a delivery " +
                "date, and never give legal or medical advice to a customer. When you do not know the answer, " +
                "say so and offer to open a ticket with the support team. Use the metric system, and write " +
                "prices with the currency before the amount. Do not mention competitors, and do not discuss " +
                "internal processes of the company."
    }
}
