package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.ProcessLineRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * vc41: Shiva pressed Cancel while patching boot and the app crashed
 * with InterruptedIOException on the reader thread. These tests run a
 * real child process, cancel mid-output, and prove no exception
 * escapes on any thread.
 */
class ProcessLineRunnerTest {

    @Test
    fun cancelDuringOutputDoesNotCrashAndReportsCancelled() {
        val uncaught = Collections.synchronizedList(mutableListOf<Throwable>())
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            val cancelled = AtomicBoolean(false)
            val lines = Collections.synchronizedList(mutableListOf<String>())
            val process = ProcessBuilder(
                "sh", "-c",
                "i=0; while true; do echo line-\$i; i=\$((i+1)); sleep 0.01; done",
            ).redirectErrorStream(true).start()
            val canceller = Thread {
                Thread.sleep(300)
                cancelled.set(true)
            }.apply { isDaemon = true; start() }
            try {
                ProcessLineRunner.run(process, { lines += it }, { cancelled.get() })
                fail("expected Cancelled")
            } catch (e: ProcessLineRunner.Cancelled) {
                // Expected: cancel is a normal outcome, not a crash.
            }
            canceller.join(2_000)
            Thread.sleep(300) // let any stray reader exception surface
            assertTrue("process must be dead", !process.isAlive)
            assertTrue("some output was read", lines.isNotEmpty())
            assertTrue("no uncaught exceptions: $uncaught", uncaught.isEmpty())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
    }

    @Test
    fun normalExitReturnsCodeAndAllLines() {
        val lines = Collections.synchronizedList(mutableListOf<String>())
        val process = ProcessBuilder("sh", "-c", "echo one; echo two; exit 3")
            .redirectErrorStream(true).start()
        val exit = ProcessLineRunner.run(process, { lines += it }, { false })
        assertEquals(3, exit)
        assertEquals(listOf("one", "two"), lines.toList())
    }

    @Test
    fun throwingLogSinkDoesNotKillReader() {
        val process = ProcessBuilder("sh", "-c", "echo a; echo b; echo c")
            .redirectErrorStream(true).start()
        val exit = ProcessLineRunner.run(
            process,
            { throw RuntimeException("log sink broken") },
            { false },
        )
        assertEquals(0, exit)
    }

    @Test
    fun immediateCancelBeforeOutput() {
        val process = ProcessBuilder("sh", "-c", "sleep 30")
            .redirectErrorStream(true).start()
        try {
            ProcessLineRunner.run(process, {}, { true })
            fail("expected Cancelled")
        } catch (e: ProcessLineRunner.Cancelled) {
        }
        assertTrue(!process.isAlive)
    }
}
