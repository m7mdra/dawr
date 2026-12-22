package dawr.cli

import dawr.core.ProcessRef
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StopWithUsTest {
    private val stopped = CopyOnWriteArrayList<ProcessRef>()
    private val command = ProcessRef(4_711, 1)

    @Test
    fun `a signal while the command starts waits for it and stops it`() {
        StopWithUs { stopped += it }.use { guard ->
            val starting = CountDownLatch(1)
            val main = thread {
                guard.start {
                    starting.countDown()
                    Thread.sleep(200)
                    command
                }
            }
            starting.await()

            val signal = thread { guard.stop() }
            main.join()
            while (stopped.isEmpty() && signal.isAlive) Thread.sleep(5)

            assertEquals(listOf(command), stopped)
            guard.finished()
        }
    }

    @Test
    fun `after a signal no command starts`() {
        StopWithUs { stopped += it }.use { guard ->
            guard.stop()
            val started = CountDownLatch(1)
            thread(isDaemon = true) {
                guard.start {
                    started.countDown()
                    command
                }
            }

            assertFalse(started.await(300, TimeUnit.MILLISECONDS))
        }
        assertEquals(emptyList(), stopped)
    }

    @Test
    fun `a failure stops the command, and a command that has ended is left alone`() {
        runCatching {
            StopWithUs { stopped += it }.use { guard ->
                guard.start { command }
                error("broken")
            }
        }
        assertEquals(listOf(command), stopped)

        StopWithUs { stopped += it }.use { guard ->
            guard.start { command }
            guard.finished()
        }
        assertTrue(stopped.size == 1)
    }
}
