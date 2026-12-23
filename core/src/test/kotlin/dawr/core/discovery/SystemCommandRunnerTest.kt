package dawr.core.discovery

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import java.nio.file.Files
import java.time.Duration
import kotlin.concurrent.thread
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SystemCommandRunnerTest {
    private val runner = SystemCommandRunner(timeout = Duration.ofSeconds(2))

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
        val marker = "7${System.nanoTime() % 100_000_000}"
        val tools = RunningTools()
        val runner = SystemCommandRunner(tools = tools)
        fun caller(seconds: String) = thread(isDaemon = true) { runCatching { runner.run(listOf("/bin/sh", "-c", "sleep $seconds; true")) } }
        fun runs(seconds: String) = ProcessHandle.allProcesses().anyMatch { "sleep $seconds" in it.info().commandLine().orElse("") }
        val callers = List(3) { caller("$marker.$it") }
        while (!(0..2).all { runs("$marker.$it") }) Thread.sleep(20)

        tools.stop()
        val late = caller("$marker.9")

        Thread.sleep(500)
        assertFalse(runs(marker))
        assertTrue((callers + late).all { it.isAlive })
        (callers + late).forEach { it.interrupt() }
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

    @Test
    fun `a tool that reads input sees none`() {
        assertEquals("end\n", sh("cat; echo end"))
    }
}
