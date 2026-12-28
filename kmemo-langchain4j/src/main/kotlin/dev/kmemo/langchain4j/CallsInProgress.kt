package dev.kmemo.langchain4j

/**
 * The calls this thread is in the middle of computing.
 *
 * Concurrent callers asking the same thing wait for one answer. Two caching layers over the same cache,
 * one inside the other, ask the same thing on the same thread, and the inner one would wait for the
 * outer one forever.
 */
internal object CallsInProgress {

    private val calls = ThreadLocal<MutableSet<List<Any>>>()

    fun <T> enter(call: List<Any>, nested: () -> T, compute: () -> T): T {
        val current = calls.get() ?: mutableSetOf<List<Any>>().also(calls::set)
        if (!current.add(call)) return nested()
        try {
            return compute()
        } finally {
            current.remove(call)
            if (current.isEmpty()) calls.remove()
        }
    }
}
