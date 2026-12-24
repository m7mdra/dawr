package dawr.core.discovery

import dawr.core.ProcessRef
import dawr.core.toolControl
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir
import java.io.FileInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.io.path.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class SystemCommandRunnerTest {
    private val runner = SystemCommandRunner(timeout = Duration.ofSeconds(2))
    private val processes = toolControl()

    private fun sh(script: String) = runner.run(listOf("/bin/sh", "-c", script))

    private fun <T> seconds(block: () -> T): Double {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1e9
    }

    @BeforeEach
    fun needsShell() = assumeTrue(Files.isExecutable(Path("/bin/sh")))

    @Test
    fun `returns what the tool printed`() {
        assertEquals("one\ntwo\n", sh("echo one; echo two; echo noise >&2"))
    }

    @Test
    fun `large output on both streams does not block`() {
        assertEquals(300_000, sh("head -c 300000 /dev/zero | tr '\\0' x; head -c 300000 /dev/zero | tr '\\0' y >&2").length)
    }

    @Test
    fun `a failing tool gives its exit code and its first error line`() {
        val failure = assertFailsWith<ToolFailedException> { sh("echo; echo 'cannot connect' >&2; echo more >&2; exit 3") }

        assertEquals("exit code 3: cannot connect", failure.message)
        assertEquals(3, failure.exitCode)
    }

    @Test
    fun `a tool that does not exist is a tool failure`() {
        assertFailsWith<ToolFailedException> { runner.run(listOf("/nope/adb", "devices")) }
    }

    @Test
    fun `an interrupted caller stops its tool`() {
        val marker = "5${System.nanoTime() % 100_000_000}"
        val caller = Thread { runCatching { SystemCommandRunner().run(listOf("/bin/sh", "-c", "sleep $marker; true")) } }.apply { start() }
        fun runs() = ProcessHandle.allProcesses().anyMatch { marker in it.info().commandLine().orElse("") }
        while (!runs()) Thread.sleep(20)

        caller.interrupt()
        caller.join(2_000)

        Thread.sleep(200)
        assertTrue(!caller.isAlive && !runs())
    }

    @Test
    fun `after a stop no tool is left, none starts and nobody goes on`() {
        val marker = "47.${System.nanoTime() % 100_000_000}"
        val tools = RunningTools()
        val runner = SystemCommandRunner(tools = tools)
        fun caller(seconds: String) = thread(isDaemon = true) { runCatching { runner.run(listOf("/bin/sh", "-c", "sleep $seconds; true")) } }
        fun runs(seconds: String) = ProcessHandle.allProcesses().anyMatch { "sleep $seconds" in it.info().commandLine().orElse("") }
        val callers = List(3) { caller("$marker$it") }
        while (!(0..2).all { runs("$marker$it") }) Thread.sleep(20)

        tools.stop()
        val late = caller("${marker}9")

        Thread.sleep(500)
        assertFalse(runs(marker))
        assertTrue((callers + late).all { it.isAlive })
        (callers + late).forEach { it.interrupt() }
    }

    @Test
    fun `a stop deletes the temp files, and nobody gets a new one`() {
        val tools = RunningTools()
        val files = LinkedBlockingQueue<Path>()
        fun caller() = thread(isDaemon = true) { runCatching { tools.withTempFile { files.add(it); Thread.sleep(60_000) } } }
        val first = caller()
        val file = files.take()
        assertTrue(file.exists())

        tools.stop()
        val late = caller()

        assertFalse(file.exists())
        assertNull(files.poll(300, TimeUnit.MILLISECONDS))
        listOf(first, late).forEach { it.interrupt() }
    }

    @Test
    fun `a stop also gets the children that a tool is just starting`() {
        val marker = "47.${System.nanoTime() % 100_000_000}"
        val script = "i=0; while [ \$i -lt 40 ]; do sleep $marker & i=\$((i+1)); done; wait"
        repeat(20) { round ->
            val tools = RunningTools()
            tools.start { processes.start(listOf("/bin/sh", "-c", script), System.getenv()) }
            Thread.sleep(5L + round)

            tools.stop()
        }

        Thread.sleep(200)
        val left = ProcessHandle.allProcesses().filter { marker in it.info().commandLine().orElse("") }.toList()
        left.forEach { it.destroyForcibly() }
        assertEquals(0, left.size)
    }

    @Test
    fun `a start that hangs does not hold up a stop, and its tool ends as well`() {
        val tools = RunningTools()
        val begun = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val tool = AtomicReference<ProcessRef>()
        val caller = thread(isDaemon = true) {
            tools.start {
                begun.countDown()
                goOn.await()
                processes.start(listOf("/bin/sh", "-c", "sleep 47; true"), System.getenv()).also(tool::set)
            }
        }
        begun.await()

        // A thread that waits for a lock cannot be interrupted, so the test does not wait for it.
        val stop = thread(isDaemon = true) { tools.stop() }
        stop.join(5_000)
        val stopped = !stop.isAlive
        goOn.countDown()

        assertTrue(stopped)
        while (tool.get()?.let(processes::isAlive) != false) Thread.sleep(20)
        assertTrue(caller.isAlive)
        caller.interrupt()
    }

    @Test
    fun `a tool that hangs is stopped with its children`() {
        val marker = "3${System.nanoTime() % 100_000_000}"

        val took = seconds {
            val failure = assertFailsWith<ToolFailedException> { sh("sleep $marker; true") }
            assertEquals("no answer in 2 seconds", failure.message)
            assertNull(failure.exitCode)
        }

        assertTrue(took < 5, "took $took seconds")
        Thread.sleep(200)
        assertTrue(ProcessHandle.allProcesses().noneMatch { it.info().commandLine().orElse("").contains("sleep $marker") })
    }

    @Test
    fun `a server that the tool leaves behind does not block`() {
        val took = seconds { assertEquals("started\n", sh("sleep 4 & echo started")) }

        assertTrue(took < 1.5, "took $took seconds")
    }

    /** Whoever waits for such a file would wait for a server that the tool leaves behind. */
    @Test
    fun `a tool gets no open file of this process`() {
        val files = List(20) { FileInputStream("/dev/null") }

        val open = sh("ls /dev/fd").trim().lines()

        files.forEach { it.close() }
        assertTrue(open.size < 8, "$open")
    }

    @Test
    fun `an emulator that stays gets no open file of this process either`(@TempDir temp: Path) {
        val files = List(20) { FileInputStream("/dev/null") }
        val log = temp.resolve("log")

        startDetached(listOf("/bin/sh", "-c", "ls /dev/fd; echo done"), log)

        val deadline = System.nanoTime() + 20_000_000_000
        while (!log.exists() || "done" !in log.readText()) if (System.nanoTime() < deadline) Thread.sleep(20) else fail("no log")
        files.forEach { it.close() }
        assertTrue(log.readText().lines().size < 10, log.readText())
    }

    @Test
    fun `a tool that reads input sees none`() {
        assertEquals("end\n", sh("cat; echo end"))
    }
}
