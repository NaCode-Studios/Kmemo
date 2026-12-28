package dev.kmemo.langchain4j

import dev.kmemo.Embedder
import dev.kmemo.SemanticCache
import dev.kmemo.TokenPrices
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import dev.langchain4j.agent.tool.ToolExecutionRequest
import dev.langchain4j.agent.tool.ToolSpecification
import dev.langchain4j.data.message.AiMessage
import dev.langchain4j.data.message.ChatMessage
import dev.langchain4j.data.message.ImageContent
import dev.langchain4j.data.message.SystemMessage
import dev.langchain4j.data.message.TextContent
import dev.langchain4j.data.message.ToolExecutionResultMessage
import dev.langchain4j.data.message.UserMessage
import dev.langchain4j.model.ModelProvider
import dev.langchain4j.model.chat.Capability
import dev.langchain4j.model.chat.ChatModel
import dev.langchain4j.model.chat.ChatRequestOptions
import dev.langchain4j.model.chat.request.ChatRequest
import dev.langchain4j.model.chat.request.ChatRequestParameters
import dev.langchain4j.model.chat.request.DefaultChatRequestParameters
import dev.langchain4j.model.chat.request.ResponseFormat
import dev.langchain4j.model.chat.response.ChatResponse
import dev.langchain4j.model.output.FinishReason
import dev.langchain4j.model.output.TokenUsage
import org.junit.jupiter.api.Timeout
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What a cached answer may be reused for, through the wrapper an application calls. */
class CachingChatModelKeyTest {

    /** Bag of words: the longer the text two prompts share, the closer they score, as in a real model. */
    private val embedder = Embedder { text ->
        val vector = FloatArray(512)
        val tokens = text.lowercase().split(Regex("\\W+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) vector[0] = 1.0f
        for (token in tokens) vector[Math.floorMod(token.hashCode(), 512)] += 1.0f
        vector
    }

    private val cache = SemanticCache(embedder)
    private val question = UserMessage.from("What is the capital of France?")

    @Test
    fun `an answer from one model is not served to a caller of another`() {
        val small = CachingChatModel(scripted(named("gpt-4o-mini")) { "from mini" }, cache)
        val large = CachingChatModel(scripted(named("gpt-4o")) { "from 4o" }, cache)

        assertEquals("from mini", small.ask(question))
        assertEquals("from 4o", large.ask(question))
    }

    @Test
    fun `models that give no name are told apart by their type`() {
        val scripted = CachingChatModel(scripted { "from one" }, cache)
        val other = CachingChatModel(
            object : ChatModel {
                override fun doChat(request: ChatRequest): ChatResponse = reply("from another")
            },
            cache,
        )

        assertEquals("from one", scripted.ask(question))
        assertEquals("from another", other.ask(question))
    }

    @Test
    fun `a model named in the request counts as much as one set on the model`() {
        val model = CachingChatModel(scripted(named("gpt-4o")) { "from ${it.modelName()}" }, cache)

        assertEquals("from gpt-4o", model.ask(question))
        assertEquals("from o3", model.chat(request(question) { modelName("o3") }).aiMessage().text())
        assertEquals("from gpt-4o", model.chat(request(question) { modelName("gpt-4o") }).aiMessage().text())
    }

    @Test
    fun `two questions under one long system prompt are two questions`() {
        val model = CachingChatModel(scripted { "about: ${(it.messages().last() as UserMessage).singleText()}" }, cache)
        val desk = SystemMessage.from(SUPPORT_DESK)

        model.ask(desk, UserMessage.from("How do I reset my password?"))

        assertEquals(
            "about: What is your refund policy?",
            model.ask(desk, UserMessage.from("What is your refund policy?")),
        )
    }

    @Test
    fun `the same question after another exchange is answered again`() {
        val model = counting()
        fun after(answer: String) = model.ask(UserMessage.from("Hello"), AiMessage.from(answer), question)

        assertEquals("answer 1", after("Hi"))
        assertEquals("answer 2", after("Good evening"))
        assertEquals("answer 1", after("Hi"))
    }

    @Test
    fun `prose is not served to a caller who asked for JSON`() {
        val model = counting()
        model.ask(question)

        val structured = request(question) { responseFormat(ResponseFormat.JSON) }
        assertEquals("answer 2", model.chat(structured).aiMessage().text())
    }

    @Test
    fun `an answer given with tools at hand is another answer`() {
        val model = counting()
        val weather = ToolSpecification.builder().name("weather").description("Current weather").build()
        model.ask(question)

        assertEquals("answer 2", model.chat(request(question) { toolSpecifications(weather) }).aiMessage().text())
    }

    @Test
    fun `the same question about another image is answered again`() {
        val model = counting()
        fun about(url: String) =
            model.ask(UserMessage.from(TextContent.from("What is in this picture?"), ImageContent.from(url)))

        assertEquals("answer 1", about("https://example.com/cat.png"))
        assertEquals("answer 2", about("https://example.com/dog.png"))
        assertEquals("answer 1", about("https://example.com/cat.png"))
    }

    @Test
    fun `an answer built on a tool result is not kept`() {
        val model = counting()
        val call = ToolExecutionRequest.builder().id("1").name("weather").arguments("{}").build()
        fun ask() = model.ask(question, AiMessage.from(call), ToolExecutionResultMessage.from(call, "21 degrees"))

        assertEquals("answer 1", ask())
        assertEquals("answer 2", ask())
    }

    @Test
    fun `an answer that asks for a tool is not kept`() {
        val call = ToolExecutionRequest.builder().id("1").name("weather").arguments("{}").build()
        val delegate = ScriptedModel(respond = {
            ChatResponse.builder().aiMessage(AiMessage.from("Let me check.", listOf(call))).build()
        })
        val model = CachingChatModel(delegate, cache)
        model.ask(question)

        assertEquals(true, model.chat(question).aiMessage().hasToolExecutionRequests())
        assertEquals(2, delegate.calls)
    }

    @Test
    fun `an answer cut off at the token limit is not kept`() {
        var calls = 0
        val model = CachingChatModel(
            ScriptedModel(respond = {
                ChatResponse.builder().aiMessage(AiMessage.from("answer ${++calls}"))
                    .finishReason(if (calls == 1) FinishReason.LENGTH else FinishReason.STOP).build()
            }),
            cache,
        )
        model.ask(question)

        assertEquals("answer 2", model.ask(question))
    }

    /** The class says nothing about it in `toString`, as LangChain4j's own Responses API parameters do. */
    @Test
    fun `a parameter only one provider has separates answers too`() {
        val model = counting()
        fun continuing(id: String) = model.chat(
            ChatRequest.builder().messages(question).parameters(ConversationParameters(id)).build(),
        ).aiMessage().text()

        assertEquals("answer 1", continuing("resp_1"))
        assertEquals("answer 2", continuing("resp_2"))
        assertEquals("answer 1", continuing("resp_1"))
    }

    @Test
    fun `a request with options is cached and reaches the model with them`() {
        val delegate = object : ChatModel {
            var seen: ChatRequestOptions? = null
            override fun chat(request: ChatRequest, options: ChatRequestOptions): ChatResponse {
                seen = options
                return reply("Paris")
            }
        }
        val model = CachingChatModel(delegate, cache)
        val options = ChatRequestOptions.builder().build()
        val request = ChatRequest.builder().messages(question).build()

        assertEquals("Paris", model.chat(request, options).aiMessage().text())
        assertEquals(options, delegate.seen)
        delegate.seen = null
        assertEquals("Paris", model.chat(request, options).aiMessage().text())
        assertNull(delegate.seen)
    }

    @Test
    fun `an asynchronous request goes to the model`() {
        val delegate = object : ChatModel {
            override fun doChatAsync(request: ChatRequest): CompletableFuture<ChatResponse> =
                CompletableFuture.completedFuture(reply("Paris"))
        }

        assertEquals("Paris", CachingChatModel(delegate, cache).chatAsync("What is the capital of France?").get())
    }

    @Test
    fun `what the model can do is still visible through the cache`() {
        val parameters = named("gpt-4o")
        val delegate = object : ChatModel {
            override fun supportedCapabilities() = setOf(Capability.RESPONSE_FORMAT_JSON_SCHEMA)
            override fun defaultRequestParameters() = parameters
            override fun provider() = ModelProvider.OPEN_AI
        }
        val model = CachingChatModel(delegate, cache)

        assertEquals(setOf(Capability.RESPONSE_FORMAT_JSON_SCHEMA), model.supportedCapabilities())
        assertEquals(parameters, model.defaultRequestParameters())
        assertEquals(ModelProvider.OPEN_AI, model.provider())
    }

    @Test
    fun `a hit says which model answered and counts what it saved`() {
        val priced = SemanticCache(embedder, prices = mapOf("default" to TokenPrices("USD", 0.5, 1.0)))
        val model = CachingChatModel(
            ScriptedModel(respond = {
                ChatResponse.builder().aiMessage(AiMessage.from("Paris")).modelName("gpt-4o-2024-08-06")
                    .tokenUsage(TokenUsage(12, 3)).finishReason(FinishReason.STOP).build()
            }),
            priced,
        )
        model.ask(question)

        val hit = model.chat(question)

        assertEquals("gpt-4o-2024-08-06", hit.modelName())
        assertEquals(FinishReason.STOP, hit.finishReason())
        assertNull(hit.tokenUsage(), "nothing was spent on it")
        assertEquals(12 * 0.5 + 3 * 1.0, priced.stats().savings.getValue("default").amount)
    }

    @Test
    fun `a miss embeds the question once`() {
        var embedded = 0
        val counting = SemanticCache(Embedder { embedded++; embedder.embed(it) })

        CachingChatModel(scripted { "Paris" }, counting).ask(question)

        assertEquals(1, embedded)
    }

    /** The inner wrapper would otherwise wait for the answer the outer one is waiting for. */
    @Test
    @Timeout(20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `a model wrapped twice does not wait for itself`() {
        val model = CachingChatModel(CachingChatModel(scripted(named("gpt-4o")) { "Paris" }, cache), cache)

        assertEquals("Paris", model.ask(question))
    }

    @Test
    fun `a context of your own can leave out what changes on every call`() {
        val clock = Regex("It is \\d+\\.")
        var calls = 0
        val model = CachingChatModel(scripted { "answer ${++calls}" }, cache, context = { request ->
            CachingChatModel.contextOf(request)?.map { it.replace(clock, "") }
        })

        assertEquals("answer 1", model.ask(SystemMessage.from("Be brief. It is 1."), question))
        assertEquals("answer 1", model.ask(SystemMessage.from("Be brief. It is 2."), question))
    }

    /** Every way of naming the scope that compiled in 2.4. A parameter added in the wrong place breaks one. */
    @Test
    fun `the scope can be given the ways it always could`() {
        var calls = 0
        val delegate = scripted(named("gpt-4o")) { "answer ${++calls}" }

        assertEquals("answer 1", CachingChatModel(delegate, cache) { "support" }.ask(question))
        assertEquals("answer 1", CachingChatModel(delegate, cache, { "support" }).ask(question))
        assertEquals("answer 1", CachingChatModel(delegate, cache, scope = { "support" }).ask(question))
        assertEquals("answer 2", CachingChatModel(delegate, cache).ask(question))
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

    private val listening = counting()

    private fun askAbout(value: Any): String = listening.chat(
        ChatRequest.builder().messages(question).parameters(CustomParameters(value)).build(),
    ).aiMessage().text()

    /** Parameters with room for anything, as the ones for OpenAI have in `customParameters`. */
    private class CustomParameters(@Suppress("unused") private val custom: Any) :
        DefaultChatRequestParameters(ChatRequestParameters.builder()) {
        override fun defaultedBy(that: ChatRequestParameters): ChatRequestParameters = this
    }

    private fun counting(): CachingChatModel {
        var calls = 0
        return CachingChatModel(scripted(named("gpt-4o")) { "answer ${++calls}" }, cache)
    }

    private fun named(model: String): ChatRequestParameters = ChatRequestParameters.builder().modelName(model).build()

    private fun request(
        vararg messages: ChatMessage,
        parameters: DefaultChatRequestParameters.Builder<*>.() -> Unit,
    ): ChatRequest = ChatRequest.builder().messages(*messages)
        .parameters(ChatRequestParameters.builder().apply(parameters).build()).build()

    private fun ChatModel.ask(vararg messages: ChatMessage): String? = chat(*messages).aiMessage().text()

    /** A model the way providers write one: it implements `doChat` and lets the interface do the rest. */
    private class ScriptedModel(
        private val defaults: ChatRequestParameters = DefaultChatRequestParameters.EMPTY,
        private val respond: (ChatRequest) -> ChatResponse,
    ) : ChatModel {
        var calls = 0
            private set

        override fun defaultRequestParameters(): ChatRequestParameters = defaults

        override fun doChat(request: ChatRequest): ChatResponse {
            calls++
            return respond(request)
        }
    }

    private class ConversationParameters(private val previousResponseId: String) :
        DefaultChatRequestParameters(ChatRequestParameters.builder()) {
        @Suppress("unused") // read the way the adapter reads any parameter: by looking for it
        fun previousResponseId(): String = previousResponseId
        override fun defaultedBy(that: ChatRequestParameters): ChatRequestParameters = this
    }

    private companion object {
        fun reply(text: String): ChatResponse = ChatResponse.builder().aiMessage(AiMessage.from(text)).build()

        fun scripted(
            defaults: ChatRequestParameters = DefaultChatRequestParameters.EMPTY,
            text: (ChatRequest) -> String,
        ) = ScriptedModel(defaults, respond = { request: ChatRequest -> reply(text(request)) })

        const val SUPPORT_DESK =
            "You are the support assistant of an online shop that sells outdoor clothing. Answer in a friendly " +
                "and professional tone, and keep every answer under one hundred words. Never promise a delivery " +
                "date, and never give legal or medical advice to a customer. When you do not know the answer, " +
                "say so and offer to open a ticket with the support team. Use the metric system, and write " +
                "prices with the currency before the amount."
    }
}
