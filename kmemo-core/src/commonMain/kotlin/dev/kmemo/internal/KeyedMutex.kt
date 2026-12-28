package dev.kmemo.internal

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Serializes work per key, holding a lock only while someone is actually using it.
 *
 * A plain `Map<String, Mutex>` leaks: every distinct prompt ever seen leaves a mutex behind, and a
 * cache's whole job is to see a great many distinct prompts. Striping into a fixed array fixes the
 * leak and creates a worse problem — unrelated prompts collide and serialize behind each other,
 * which for work measured in seconds of model latency is a throughput cliff.
 *
 * Not reentrant, because the underlying [Mutex] is not: taking the same key twice from one
 * coroutine deadlocks permanently, with no timeout to rescue it. In practice that means the
 * `compute` block of a coalesced call must not call back into the cache for the same prompt.
 *
 * So entries are reference-counted and removed when the last waiter leaves. The bookkeeping runs
 * under [NonCancellable] because it lives in a `finally`, and a suspending cleanup in a cancelled
 * coroutine would otherwise be skipped — leaking the very entry it exists to remove.
 */
internal class KeyedMutex {

    private class Holder {
        val mutex = Mutex()
        var waiters = 0

        /** Set once a holder left nothing behind for the others, who then stop taking turns. */
        var open = false
    }

    private val guard = Mutex()
    private val holders = HashMap<String, Holder>()

    /**
     * Runs [block] while nobody else runs one for [key].
     *
     * Taking turns is for work whose result the next in line can use. When [worthWaitingFor] says, after
     * [block], that this one left nothing to use, everybody already waiting runs at once instead of
     * repeating the same wait one after another. Whoever arrives after they have all left takes turns again.
     */
    suspend fun <T> withKeyLock(
        key: String,
        worthWaitingFor: () -> Boolean = { true },
        block: suspend () -> T,
    ): T {
        val holder = guard.withLock { holders.getOrPut(key) { Holder() }.also { it.waiters++ } }
        try {
            holder.mutex.lock()
            var held = true
            try {
                // Read under the mutex, which is also the only place it is written.
                if (holder.open) {
                    holder.mutex.unlock()
                    held = false
                }
                val result = block()
                if (held && !worthWaitingFor()) holder.open = true
                return result
            } finally {
                if (held) holder.mutex.unlock()
            }
        } finally {
            withContext(NonCancellable) {
                guard.withLock {
                    if (--holder.waiters == 0) holders.remove(key)
                }
            }
        }
    }

    /** Keys currently held or waited on. For tests: it must return to zero. */
    suspend fun size(): Int = guard.withLock { holders.size }
}
