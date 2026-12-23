package dawr.core

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@DisabledOnOs(OS.WINDOWS)
class ProcessControlTest {
    @TempDir
    lateinit var temp: Path

    private val processes = processControl()

    private val started = mutableListOf<Long>()

    /** A process that is left would keep the output of the test run open. */
    @AfterEach
    fun killAll() = started.forEach { pid ->
        ProcessHandle.of(pid).ifPresent { process -> (process.descendants().toList() + process).forEach { it.destroyForcibly() } }
    }

    private fun ProcessControl.sh(script: String) =
        start(listOf("sh", "-c", "cd '$temp'; $script"), System.getenv()).also { started += it.pid }

    private fun sh(script: String) = processes.sh(script)

    private fun written(name: String): String {
        val file = temp.resolve(name)
        val deadline = System.nanoTime() + 5_000_000_000
        while (System.nanoTime() < deadline) {
            if (file.exists() && file.readText().endsWith("\n")) return file.readText().trim()
            Thread.sleep(10)
        }
        error("no $name")
    }

    /** Java also counts a process that has ended and waits for its parent to notice. */
    private fun runs(pid: Long): Boolean {
        val state = ProcessBuilder("ps", "-o", "stat=", "-p", "$pid").start().inputReader().readText().trim()
        return state.isNotEmpty() && !state.startsWith("Z")
    }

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
    fun `a held command does nothing until it may go on`() = listOf(PosixProcesses { true }, PosixProcesses { false }).forEachIndexed { index, control ->
        fun held(name: String) = control.start(listOf("sh", "-c", "sleep .1; echo x > '$temp/$name'"), System.getenv(), held = true).also { started += it.pid }
        val process = held("out$index")
        val stopped = held("never$index")
        Thread.sleep(300)
        assertFalse(temp.resolve("out$index").exists())

        control.resume(process)
        assertEquals("x", written("out$index"))
        assertEquals(0, control.waitFor(process))

        assertNull(control.stop(stopped, Duration.ofSeconds(2)))
        assertFalse(temp.resolve("never$index").exists())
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

        assertEquals(128 + 9, processes.waitFor(process, Duration.ofSeconds(5)))
        assertTrue(Duration.ofNanos(System.nanoTime() - start) >= Duration.ofMillis(300))
        assertFalse(processes.isAlive(process))
    }

    @Test
    fun `a command is alive while something that it started runs`() {
        val process = sh("sleep 50 & echo \$! > child")
        assertEquals(0, processes.waitFor(process))
        val child = written("child").toLong()

        assertTrue(processes.isAlive(process))
        processes.stop(process, Duration.ofSeconds(5))

        assertFalse(processes.isAlive(process) || runs(child))
    }

    @Test
    fun `a command stays alive at the moment when its first process exits`() = repeat(20) {
        val process = sh("sleep 0.4 & exit")
        val end = System.nanoTime() + 200_000_000

        val looks = List(8) { it }.mapAtOnce { generateSequence { processes.isAlive(process) }.takeWhile { System.nanoTime() < end }.all { it } }

        assertFalse(false in looks)
    }

    /** As `timeout` does. It ignores the request to stop. */
    private val ownGroup = "perl -e 'setpgrp(0, 0); \$SIG{TERM} = q(IGNORE); open F, q(>child); print F qq(\$\$\\n); close F; sleep 1 while 1' &"

    @Test
    fun `a child that moved to its own group is stopped too, also by another dawr`() = listOf(processes, processControl()).forEach { control ->
        val process = sh("$ownGroup wait")
        val child = child("child")

        assertNull(control.stop(process, Duration.ofMillis(300)))

        assertFalse(control.isAlive(process) || runs(child))
        temp.resolve("child").deleteExisting()
    }

    @Test
    fun `a child with its own group belongs to the command after that has exited`() {
        val process = sh("$ownGroup while [ ! -e child ]; do sleep 0.01; done")
        assertEquals(0, processes.waitFor(process, Duration.ofSeconds(5)))
        val child = child("child")
        val other = processControl()

        assertTrue(other.isAlive(process))
        assertNull(other.stop(process, Duration.ofMillis(300)))

        assertFalse(other.isAlive(process) || runs(child))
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
    fun `in a terminal the command stays in its session and stops with its children`() {
        val inTerminal = PosixProcesses { false }
        val process = inTerminal.start(listOf("sh", "-c", "sleep 50 & echo \$! > '$temp/child'; ps -o pgid= -p \$\$ > '$temp/group'; wait"), System.getenv())
        val child = written("child").toLong()

        assertTrue(written("group").toLong() != process.pid)
        assertTrue(processes.isAlive(process))
        processes.stop(process, Duration.ofSeconds(5))

        assertFalse(processes.isAlive(process) || runs(child))
        assertEquals(128 + 15, inTerminal.waitFor(process))
    }

    /** Without a session of its own a command is known only by its children. */
    private val withoutSession = mapOf("terminal" to PosixProcesses { false }, "Java" to JavaProcesses())

    private fun child(file: String) = written(file).toLong().also { started += it }

    @Test
    fun `without a session a child that ignores the request is killed too`() = withoutSession.forEach { (name, control) ->
        val process = control.sh("(trap '' TERM; echo ready > $name-ready; while true; do sleep 0.1; done) & echo \$! > $name-child; wait")
        written("$name-ready")
        val child = child("$name-child")

        control.stop(process, Duration.ofMillis(300))

        assertFalse(control.isAlive(process) || runs(child), name)
        assertEquals(128 + 15, control.waitFor(process), name)
    }

    @Test
    fun `without a session a child has the grace time to finish, also when the command is gone`() = withoutSession.forEach { (name, control) ->
        val process = control.sh("(trap 'sleep 0.5; echo done > $name-late; exit' TERM; echo ready > $name-ready; while true; do sleep 0.1; done) & echo \$! > $name-child; wait")
        written("$name-ready")
        val child = child("$name-child")

        control.stop(process, Duration.ofSeconds(5))

        assertFalse(runs(child), name)
        assertTrue(temp.resolve("$name-late").exists(), name)
    }

    @Test
    fun `without a session a child that was seen is known after the command has exited`() = withoutSession.forEach { (name, control) ->
        val process = control.sh("sleep 50 & echo \$! > $name-child; while [ ! -e $name-go ]; do sleep 0.05; done")
        val child = child("$name-child")
        assertEquals(null, control.waitFor(process, Duration.ofMillis(50)), name)
        temp.resolve("$name-go").writeText("")
        assertEquals(0, control.waitFor(process), name)

        assertTrue(control.isAlive(process), name)
        control.stop(process, Duration.ofSeconds(5))

        assertFalse(control.isAlive(process) || runs(child), name)
    }

    @Test
    fun `in a terminal a service that detached itself is not stopped`() {
        val control = withoutSession.getValue("terminal")
        val process = control.sh("perl -MPOSIX -e 'POSIX::setsid(); open F, q(>service); print F qq(\$\$\\n); close F; exec q(sleep), 50' & wait")
        val service = written("service").toLong()
        try {
            assertEquals(null, control.waitFor(process, Duration.ofMillis(50)))

            control.stop(process, Duration.ofSeconds(5))

            assertFalse(control.isAlive(process))
            assertTrue(runs(service))
        } finally {
            ProcessHandle.of(service).ifPresent { it.destroyForcibly() }
        }
    }

    @Test
    fun `waiting has a limit`() {
        val process = sh("exec sleep 50")

        assertEquals(null, processes.waitFor(process, Duration.ofMillis(50)))

        processes.stop(process, Duration.ofSeconds(5))
        assertEquals(128 + 15, processes.waitFor(process))
    }
}
