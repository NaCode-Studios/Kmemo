package dev.kmemo.langchain4j

import dev.langchain4j.model.chat.request.ChatRequestParameters
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.UUID

/** Parameters that say who is calling, or how the call is made, and never what the answer is. */
private val ABOUT_THE_CALL = setOf(
    "user", "userId", "metadata", "safetyIdentifier", "store", "promptCacheKey", "promptCacheOptions",
    "promptCacheRetention", "streamIncludeObfuscation",
)

/**
 * Every parameter that is set, provider-specific ones included.
 *
 * Read one by one because not every parameter class has a `toString` that shows them all, and because a
 * list of known parameters would silently miss the one a provider adds next.
 */
internal fun describeParameters(parameters: ChatRequestParameters): List<String> =
    propertiesOf(parameters)
        .filter { (name, value) -> name !in ABOUT_THE_CALL && !isEmpty(value) }
        .map { (name, value) -> "parameter:$name=${describe(value)}" }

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
        .filter { it.isAccessor() && it.trySetAccessible() }
        .map { method ->
            method.name to try {
                method.invoke(target)
            } catch (e: InvocationTargetException) {
                "unreadable: ${e.targetException.javaClass.name}"
            }
        }
        .distinctBy { it.first }
        .sortedBy { it.first }

/** LangChain4j names a getter after the property, so what is left out is what every object has. */
private fun Method.isAccessor(): Boolean =
    parameterCount == 0 && !Modifier.isStatic(modifiers) && !isBridge &&
        declaringClass != Any::class.java && name != "toString" && name != "hashCode" &&
        returnType != Void.TYPE && !returnType.simpleName.endsWith("Builder")
