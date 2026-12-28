package dev.kmemo.springai

import org.springframework.ai.chat.memory.ChatMemory
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.messages.Message
import org.springframework.ai.chat.messages.ToolResponseMessage
import org.springframework.ai.chat.prompt.ChatOptions
import org.springframework.ai.content.MediaContent
import org.springframework.ai.tool.ToolCallback
import java.io.File
import java.lang.reflect.Array
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.net.URI
import java.net.URL
import java.nio.file.FileSystems
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Currency
import java.util.HexFormat
import java.util.Locale
import java.util.Optional
import java.util.UUID

/** Options that say who is calling, or how the call is made, and never what the answer is. */
private val ABOUT_THE_CALL = setOf(
    "apiKey", "credential", "organizationId", "timeout", "maxRetries", "proxy", "streamOptions", "streamUsage",
    "user", "metadata", "safetyIdentifier", "store", "promptCacheKey", "cacheOptions", "keepAlive",
)

/**
 * Every option that is set, provider-specific ones included.
 *
 * Read field by field because the option classes have no `toString`, and because a list of known options
 * would silently miss the one a provider adds next.
 */
internal fun describeOptions(options: ChatOptions): List<String> {
    val set = fieldsOf(options) ?: return listOf("options:${describe(options)}")
    return listOf("options:${options.javaClass.name}") +
        set.filter { (name, value) -> name !in ABOUT_THE_CALL && !isEmpty(value) }
            .map { (name, value) -> "option:$name=${describe(value)}" }
}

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

/** Something in a request takes more reading than a cache lookup is worth. */
private class TooLargeToCompare : RuntimeException(null, null, false, false)

/** What [describe] returns, or `null` when it came across something too large to be compared. */
internal fun <T> unlessTooLarge(describe: () -> T): T? = try {
    describe()
} catch (_: TooLargeToCompare) {
    null
}

private fun describe(value: Any?): String = Description().of(value)

/**
 * Renders one value so that two values that differ never read the same.
 *
 * The fields are read, and not `toString` or the getters. Those are written for whoever looks at a log or
 * uses the object, so they mask, shorten and leave out, and what they leave out would be served across.
 *
 * What cannot be read is described by its identity. That costs a hit when an equal copy shows up, which is
 * the cheaper of the two mistakes.
 */
private class Description {

    private val within = ArrayList<Any>()
    private var values = 0

    fun of(value: Any?): String = when {
        value == null -> "null"
        value is CharSequence -> quoted(value)
        value is Boolean || value is Number && isFromTheJdk(value) -> value.toString()
        value is Enum<*> -> "${value.declaringJavaClass.name}.${value.name}"
        value is Class<*> -> value.name
        value is ByteArray ->
            "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value))
        saysItAll(value) -> "${value.javaClass.name}(${quoted(value.toString())})"
        else -> nested(value)
    }

    private fun nested(value: Any): String {
        // Something that contains itself reads as how far up it is, which is as much as there is to know.
        val ancestor = within.indexOfLast { it === value }
        if (ancestor >= 0) return "^${within.size - ancestor}"
        if (++values > MAX_VALUES || within.size >= MAX_DEPTH) throw TooLargeToCompare()
        within += value
        try {
            return when (value) {
                is ToolCallback -> with(value.toolDefinition) { listOf(name(), description(), inputSchema()) }
                    .map(::of).toString()
                is Map<*, *> -> value.entries.map { (key, entry) -> "${of(key)}=${of(entry)}" }.sorted().toString()
                is Set<*> -> value.map(::of).sorted().toString()
                is Collection<*> -> value.map(::of).toString()
                is Optional<*> -> "optional(${of(value.orElse(null))})"
                else -> if (value.javaClass.isArray) elementsOf(value).map(::of).toString() else read(value)
            }
        } finally {
            within.removeAt(within.lastIndex)
        }
    }

    private fun read(value: Any): String {
        val shape = SHAPES.get(value.javaClass)
        val fields = shape.fields
        return when {
            fields == null || !shape.isValue -> identityOf(value, shape)
            fields.isEmpty() -> "${value.javaClass.name}(${quoted(value.toString())})"
            else -> fields.joinToString(",", "${value.javaClass.name}(", ")") { "${it.name}=${of(it.get(value))}" }
        }
    }

    private fun identityOf(value: Any, shape: Shape): String {
        val text = if (shape.hasText) quoted(value.toString()) else ""
        return "${value.javaClass.name}@$PROCESS-${System.identityHashCode(value)}$text"
    }

    private companion object {
        /** Far above any request seen, and well under what a lookup may cost. */
        const val MAX_VALUES = 100_000
        const val MAX_DEPTH = 100
    }
}

/** What there is to read in a type, worked out once for each. */
private class Shape(type: Class<*>) {

    /** Every field an instance has, its parents' included, or `null` when the type keeps them closed. */
    val fields: List<Field>? = generateSequence(type) { it.superclass }
        .flatMap { it.declaredFields.asSequence() }
        .filterNot { Modifier.isStatic(it.modifiers) || it.name in HASH_OF_THE_REST }
        .sortedWith(compareBy({ it.name }, { it.declaringClass.name }))
        .toList()
        .takeIf { all -> all.all(Field::trySetAccessible) }

    val hasText: Boolean = type.getMethod("toString").declaringClass != Any::class.java

    /**
     * Whether an instance stands for what is in it.
     *
     * One that has its own `equals` or shows a field does. One that shows nothing is a service or a
     * function, and stays the same while what it counts or caches changes.
     */
    val isValue: Boolean =
        if (fields.isNullOrEmpty()) hasText
        else type.getMethod("equals", Any::class.java).declaringClass != Any::class.java || showsOneOf(type, fields)

    private fun showsOneOf(type: Class<*>, fields: List<Field>): Boolean {
        val getters = type.methods.filter { it.parameterCount == 0 && !Modifier.isStatic(it.modifiers) }.map { it.name }
        return fields.any { field ->
            val name = field.name.replaceFirstChar(Char::uppercase)
            field.name in getters || "get$name" in getters || "is$name" in getters
        }
    }

    private companion object {
        /** Kept by some types once it was asked for, so the same value would read differently after that. */
        val HASH_OF_THE_REST = setOf("hashCode", "hashCode\$delegate")
    }
}

private val SHAPES = object : ClassValue<Shape>() {
    override fun computeValue(type: Class<*>): Shape = Shape(type)
}

/** Identity codes repeat from one process to the next, and a store can be shared by many. */
private val PROCESS = UUID.randomUUID()

/** The fields of [target] by name, or `null` when they cannot be read. */
private fun fieldsOf(target: Any): List<Pair<String, Any?>>? =
    SHAPES.get(target.javaClass).fields?.map { it.name to it.get(target) }

private fun isEmpty(value: Any?): Boolean =
    value == null || (value as? Collection<*>)?.isEmpty() == true || (value as? Map<*, *>)?.isEmpty() == true

private fun quoted(text: Any): String = "\"" + text.toString().replace("\\", "\\\\").replace("\"", "\\\"") + "\""

private fun elementsOf(array: Any): List<Any?> = List(Array.getLength(array)) { Array.get(array, it) }

private fun isFromTheJdk(value: Any): Boolean = value.javaClass.name.startsWith("java.")

/** The types of the JDK that keep their fields closed and whose text is all there is to them. */
private fun saysItAll(value: Any): Boolean = when (value) {
    is Char, is UUID, is URI, is URL, is Locale, is Currency, is File -> true
    is Path -> value.fileSystem == FileSystems.getDefault()
    else -> value.javaClass.name.startsWith("java.time.")
}
