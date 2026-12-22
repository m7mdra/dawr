package dawr.core

import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@DisabledOnOs(OS.WINDOWS)
class ProcessControlTest {
    @TempDir
    lateinit var temp: Path

    private val processes = processControl()

    private fun sh(script: String) = processes.start(listOf("sh", "-c", "cd '$temp'; $script"), System.getenv())

    private fun written(name: String): String {
        val file = temp.resolve(name)
        val deadline = System.nanoTime() + 5_000_000_000
        while (System.nanoTime() < deadline) {
            if (file.exists() && file.readText().endsWith("\n")) return file.readText().trim()
            Thread.sleep(10)
        }
        error("no $name")
    }

    private fun runs(pid: Long) = ProcessHandle.of(pid).map { it.isAlive }.orElse(false)

    @Test
    fun `a command gets its arguments and environment, and its exit code comes back`() {
        val script = "echo \"\$1 \$DAWR_X\" > '$temp/out'; exit 7"
        val process = processes.start(listOf("sh", "-c", script, "sh", "a b"), System.getenv() + ("DAWR_X" to "\u062f"))

        assertEquals(7, processes.waitFor(process))
        assertEquals("a b \u062f", written("out"))
        assertEquals(0, processes.waitFor(processes.start(listOf("true"), System.getenv())))
    }

    @Test
    fun `a command that cannot run says why`() {
        assertEquals(127, assertFailsWith<CannotRunException> { processes.start(listOf("no-such-tool"), System.getenv()) }.exitCode)
        assertEquals(126, assertFailsWith<CannotRunException> { processes.start(listOf("$temp"), System.getenv()) }.exitCode)
    }

    @Test
    fun `stopping a command stops everything it started, but not a service that detached itself`() {
        val detach = "perl -MPOSIX -e 'exit if fork(); POSIX::setsid(); open F, q(>service); print F qq(\$\$\\n); close F; exec q(sleep), 50'"
        val process = sh("sleep 50 & echo \$! > child; $detach; wait")
        val child = written("child").toLong()
        val service = written("service").toLong()
        try {
            assertTrue(processes.isAlive(process) && runs(child) && runs(service))

            processes.stop(process, Duration.ofSeconds(5))

            assertEquals(128 + 15, processes.waitFor(process))
            assertFalse(processes.isAlive(process) || runs(child))
            assertTrue(runs(service))
        } finally {
            ProcessHandle.of(service).ifPresent { it.destroyForcibly() }
        }
    }

    @Test
    fun `a command that ignores the request is killed after the grace time`() {
        val process = sh("trap '' TERM; echo ready > ready; while true; do sleep 0.1; done")
        written("ready")
        val start = System.nanoTime()

        processes.stop(process, Duration.ofMillis(300))

        assertEquals(128 + 9, processes.waitFor(process))
        assertTrue(Duration.ofNanos(System.nanoTime() - start) >= Duration.ofMillis(300))
        assertFalse(processes.isAlive(process))
    }

    @Test
    fun `a command is alive while something of its group runs`() {
        val process = sh("sleep 50 & echo \$! > child")
        assertEquals(0, processes.waitFor(process))
        val child = written("child").toLong()

        assertTrue(processes.isAlive(process))
        processes.stop(process, Duration.ofSeconds(5))

        assertFalse(processes.isAlive(process) || runs(child))
    }

    @Test
    fun `another process with the same pid is not the command, and is left alone`() {
        val process = sh("exec sleep 50")
        val earlier = process.copy(startedAt = process.startedAt - 60_000)

        assertFalse(processes.isAlive(earlier))
        processes.stop(earlier, Duration.ofSeconds(1))

        assertTrue(processes.isAlive(process))
        assertEquals(ProcessHandle.current().pid(), processes.parentOf(process))
        processes.stop(process, Duration.ofSeconds(5))
    }

    @Test
    fun `in a terminal the command stays in its group and stops with its children`() {
        val inTerminal = PosixProcesses { false }
        val process = inTerminal.start(listOf("sh", "-c", "sleep 50 & echo \$! > '$temp/child'; ps -o pgid= -p \$\$ > '$temp/group'; wait"), System.getenv())
        val child = written("child").toLong()

        assertTrue(written("group").toLong() != process.pid)
        assertTrue(processes.isAlive(process))
        processes.stop(process, Duration.ofSeconds(5))

        assertFalse(processes.isAlive(process) || runs(child))
        assertEquals(128 + 15, inTerminal.waitFor(process))
    }

    @Test
    fun `waiting has a limit`() {
        val process = sh("exec sleep 50")

        assertEquals(null, processes.waitFor(process, Duration.ofMillis(50)))

        processes.stop(process, Duration.ofSeconds(5))
        assertEquals(128 + 15, processes.waitFor(process))
    }
}
