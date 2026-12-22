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

class SystemCommandRunner(private val timeout: Duration = Duration.ofSeconds(20)) : CommandRunner {
    override fun run(command: List<String>): String = withTempFile { output ->
        withTempFile { errors ->
            val process = start(command, output, errors)
            process.outputStream.close()
            val finished = try {
                process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)
            } catch (stopped: InterruptedException) {
                kill(process)
                throw stopped
            }
            if (!finished) {
                kill(process)
                throw ToolFailedException("no answer in ${timeout.toSeconds()} seconds")
            }
            if (process.exitValue() != 0) {
                val reason = (errors.readText().lines() + output.readText().lines()).firstOrNull { it.isNotBlank() }
                throw ToolFailedException("exit code ${process.exitValue()}" + reason?.let { ": ${it.trim()}" }.orEmpty(), process.exitValue())
            }
            output.readText()
        }
    }

    private fun kill(process: Process) {
        process.descendants().forEach { it.destroyForcibly() }
        process.destroyForcibly()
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
