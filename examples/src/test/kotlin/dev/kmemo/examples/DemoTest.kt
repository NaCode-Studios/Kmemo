package dev.kmemo.examples

import dev.kmemo.store.InMemoryStore
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains

/** The output in `examples/README.md` is what the demo prints. */
class DemoTest {

    @Test
    fun `the demo prints what its README says`() = runBlocking {
        val cache = demoCache(InMemoryStore())
        cache.warm(faq)
        val printed = questions.map { describe(cache, it) }.joinToString("\n")
        assertContains(File("README.md").readText(), printed)
    }
}
