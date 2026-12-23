package dawr.core.discovery

import dawr.core.PosixProcesses
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readText

/** [exitCode] is null when the tool did not start or did not finish. */
class ToolFailedException(message: String, val exitCode: Int? = null) : Exception(message)

/** Runs a tool and returns what it printed. Throws [ToolFailedException] when the tool fails. */
fun interface CommandRunner {
    fun run(command: List<String>): String
}

/** The tools that run now. They stop when this process is asked to stop. */
class RunningTools {
    private val running = mutableSetOf<Process>()
    private var stopping = false

    fun start(begin: () -> Process): Process = unlessStopping { begin().also(running::add) }

    fun ended(tool: Process) = unlessStopping { running -= tool }

    @Synchronized
    fun stop() {
        stopping = true
        running.forEach(::kill)
    }

    /** Never returns after a stop: a claim must not go on with what the other tools have found. */
    private fun <T> unlessStopping(block: () -> T): T {
        synchronized(this) { if (!stopping) return block() }
        while (true) Thread.sleep(Long.MAX_VALUE)
    }

    companion object {
        val ofThisProcess by lazy { RunningTools().also { Runtime.getRuntime().addShutdownHook(Thread(it::stop)) } }
    }
}

private fun kill(tool: Process) {
    tool.descendants().forEach { it.destroyForcibly() }
    tool.destroyForcibly()
}

class SystemCommandRunner(
    private val timeout: Duration = Duration.ofSeconds(20),
    private val tools: RunningTools = RunningTools.ofThisProcess,
) : CommandRunner {
    override fun run(command: List<String>): String = withTempFile { output ->
        withTempFile { errors ->
            val process = tools.start { start(command, output, errors) }
            val finished = try {
                process.outputStream.close()
                process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS).also { if (!it) kill(process) }
            } catch (stopped: InterruptedException) {
                kill(process)
                throw stopped
            } finally {
                tools.ended(process)
            }
            if (!finished) throw ToolFailedException("no answer in ${timeout.toSeconds()} seconds")
            if (process.exitValue() != 0) {
                val reason = (errors.readText().lines() + output.readText().lines()).firstOrNull { it.isNotBlank() }
                throw ToolFailedException("exit code ${process.exitValue()}" + reason?.let { ": ${it.trim()}" }.orEmpty(), process.exitValue())
            }
            output.readText()
        }
    }

    // Files, not pipes: a server that the tool leaves behind, such as adb's, keeps its pipes open.
    private fun start(command: List<String>, output: Path, errors: Path): Process =
        try {
            ProcessBuilder(command).redirectOutput(output.toFile()).redirectError(errors.toFile()).start()
        } catch (failure: IOException) {
            throw ToolFailedException("it did not start: ${failure.message}")
        }
}

/** Starts a command that stays when this process and everything in its session are stopped. Returns its pid. */
internal fun startDetached(command: List<String>, log: Path): Long {
    if (File.separatorChar != '/') {
        return ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start().pid()
    }
    val script = "log=$1; shift; exec \"$@\" > \"\$log\" 2>&1 < /dev/null"
    return PosixProcesses { true }.start(listOf("/bin/sh", "-c", script, "sh", "$log") + command, System.getenv()).pid
}

internal fun <T> withTempFile(block: (Path) -> T): T {
    val file = createTempFile("dawr")
    try {
        return block(file)
    } finally {
        // Windows cannot delete a file that a leftover server still holds.
        runCatching { file.deleteIfExists() }
    }
}
