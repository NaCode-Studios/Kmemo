package dev.kmemo.springai

import org.springframework.ai.chat.memory.ChatMemory
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.messages.Message
import org.springframework.ai.chat.messages.ToolResponseMessage
import org.springframework.ai.chat.prompt.ChatOptions
import org.springframework.ai.content.MediaContent
import org.springframework.ai.tool.ToolCallback
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID

/** Options that say who is calling, or how the call is made, and never what the answer is. */
private val ABOUT_THE_CALL = setOf(
    "apiKey", "credential", "organizationId", "timeout", "maxRetries", "proxy", "streamOptions", "streamUsage",
    "user", "metadata", "safetyIdentifier", "store", "promptCacheKey", "cacheOptions", "keepAlive",
)

/**
 * Every option that is set, provider-specific ones included.
 *
 * Read property by property because the option classes have no `toString`, and because a list of known
 * options would silently miss the one a provider adds next.
 */
internal fun describeOptions(options: ChatOptions): List<String> =
    listOf("options:${options.javaClass.name}") +
        propertiesOf(options)
            .filter { (name, value) -> name !in ABOUT_THE_CALL && !isEmpty(value) }
            .map { (name, value) -> "option:$name=${describe(value)}" }

internal fun describeParameters(parameters: Map<String, Any?>): List<String> =
    parameters.toSortedMap()
        .filterKeys { it != ChatMemory.CONVERSATION_ID }
        .map { (name, value) -> "param:$name=${describe(value)}" }

internal fun describeMessage(message: Message): List<String> = buildList {
    add("${message.messageType.value}:${message.text.orEmpty()}")
    // The ids are left out: a provider makes up a new one for every call.
    if (message is AssistantMessage) {
        message.toolCalls.forEach { add("tool-call:${describe(listOf(it.name(), it.arguments()))}") }
    }
    if (message is ToolResponseMessage) {
        message.responses.forEach { add("tool-response:${describe(listOf(it.name(), it.responseData()))}") }
    }
    if (message is MediaContent) addAll(describeMedia(message))
}

/** The name is left out: Spring AI makes up a random one when none is given. */
internal fun describeMedia(message: MediaContent): List<String> =
    message.media.map { "media:${it.mimeType}:${describe(it.data)}" }

/**
 * Renders [value] so that two values that differ never read the same.
 *
 * The opposite mistake is allowed: something that cannot be read is described by its identity, which
 * costs a hit when an equal copy shows up and never serves the wrong answer.
 */
private fun describe(value: Any?, depth: Int = 0): String = when (value) {
    null -> "null"
    is CharSequence -> "\"" + value.toString().replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    is Number, is Boolean, is Char -> value.toString()
    is Enum<*> -> value.name
    is Class<*> -> value.name
    is ByteArray -> "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value))
    is ToolCallback -> with(value.toolDefinition) { describe(listOf(name(), description(), inputSchema()), depth) }
    is Map<*, *> -> value.entries
        .map { (key, entry) -> "${describe(key, depth + 1)}=${describe(entry, depth + 1)}" }
        .sorted().joinToString(",", "{", "}")
    is Set<*> -> value.map { describe(it, depth + 1) }.sorted().joinToString(",", "{", "}")
    is Iterable<*> -> value.joinToString(",", "[", "]") { describe(it, depth + 1) }
    is Array<*> -> describe(value.asList(), depth)
    else -> describeObject(value, depth)
}

private fun describeObject(value: Any, depth: Int): String {
    val type = value.javaClass
    if (type.getMethod("toString").declaringClass != Any::class.java) {
        return "${type.name}(${describe(value.toString())})"
    }
    val properties = if (depth < MAX_DEPTH) propertiesOf(value) else emptyList()
    return if (properties.isEmpty()) {
        "${type.name}@$PROCESS-${System.identityHashCode(value)}"
    } else {
        properties.joinToString(",", "${type.name}(", ")") { (name, property) ->
            "$name=${describe(property, depth + 1)}"
        }
    }
}

private const val MAX_DEPTH = 8

/** Identity codes repeat from one process to the next, and a store can be shared by many. */
private val PROCESS = UUID.randomUUID()

private fun isEmpty(value: Any?): Boolean =
    value == null || (value as? Collection<*>)?.isEmpty() == true || (value as? Map<*, *>)?.isEmpty() == true

private fun propertiesOf(target: Any): List<Pair<String, Any?>> =
    target.javaClass.methods
        .filter { it.isGetter() && it.trySetAccessible() }
        .map { method ->
            method.name.removePrefix("get").removePrefix("is").replaceFirstChar(Char::lowercase) to try {
                method.invoke(target)
            } catch (e: InvocationTargetException) {
                "unreadable: ${e.targetException.javaClass.name}"
            }
        }
        .distinctBy { it.first }
        .sortedBy { it.first }

private val GETTER = Regex("(get|is)[A-Z].*")

private fun Method.isGetter(): Boolean =
    parameterCount == 0 && !Modifier.isStatic(modifiers) && !isBridge && name != "getClass" && GETTER.matches(name)
