package dawr.core.discovery

import dawr.core.CannotRunException
import dawr.core.OutputFiles
import dawr.core.ProcessControl
import dawr.core.ProcessRef
import dawr.core.mapAtOnce
import dawr.core.toolControl
import java.io.File
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.io.path.Path
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readText

/** [exitCode] is null when the tool did not start or did not finish. */
class ToolFailedException(message: String, val exitCode: Int? = null) : Exception(message)

/** Runs a tool and returns what it printed. Throws [ToolFailedException] when the tool fails. */
fun interface CommandRunner {
    fun run(command: List<String>): String
}

/** The tools that run now and their temp files. Both go when this process is asked to stop. */
class RunningTools {
    private val lock = ReentrantLock()
    private val noneStarts = lock.newCondition()
    private val running = mutableSetOf<ProcessRef>()
    private val files = mutableSetOf<Path>()
    private var starting = 0
    private var stopping = false

    /** [begin] runs without the lock, because a start can hang and [stop] must not wait for it. */
    fun start(begin: () -> ProcessRef): ProcessRef {
        unlessStopping { starting++ }
        var tool: ProcessRef? = null
        try {
            return begin().also { tool = it }
        } finally {
            val late = lock.withLock { tool?.let(running::add); stopping }
            if (late) tool?.let(::kill)
            lock.withLock { if (--starting == 0) noneStarts.signalAll() }
            unlessStopping {}
        }
    }

    fun ended(tool: ProcessRef) = unlessStopping { running -= tool }

    fun <T> withTempFile(block: (Path) -> T): T {
        val file = unlessStopping { createTempFile("dawr").also(files::add) }
        try {
            return block(file)
        } finally {
            delete(file)
            lock.withLock { files.remove(file) }
        }
    }

    /** Gives tools that are just starting a second, so that they end as well. */
    fun stop() {
        lock.withLock { stopping = true; running.toList() }.mapAtOnce(::kill)
        lock.withLock {
            var left = TimeUnit.SECONDS.toNanos(1)
            while (starting > 0 && left > 0) left = noneStarts.awaitNanos(left)
            files.forEach(::delete)
        }
    }

    /** Never returns after a stop: a claim must not go on with what the other tools have found. */
    private fun <T> unlessStopping(block: () -> T): T {
        lock.withLock { if (!stopping) return block() }
        while (true) Thread.sleep(Long.MAX_VALUE)
    }

    companion object {
        val ofThisProcess by lazy { RunningTools().also { Runtime.getRuntime().addShutdownHook(Thread(it::stop)) } }
    }
}

private fun kill(tool: ProcessRef) = toolControl().stop(tool, Duration.ZERO)

/** Windows cannot delete a file that a leftover server still holds. */
private fun delete(file: Path) {
    runCatching { file.deleteIfExists() }
}

class SystemCommandRunner(
    private val timeout: Duration = Duration.ofSeconds(20),
    private val tools: RunningTools = RunningTools.ofThisProcess,
) : CommandRunner {
    override fun run(command: List<String>): String = tools.withTempFile { output ->
        tools.withTempFile { errors ->
            val control = toolControl()
            // Files, not pipes: a server that the tool leaves behind, such as adb's, keeps its pipes open.
            val tool = tools.start { control.start(command, OutputFiles(output, errors)) }
            val exitCode = try {
                control.waitFor(tool, timeout).also { if (it == null) kill(tool) }
            } catch (stopped: InterruptedException) {
                kill(tool)
                throw stopped
            } finally {
                tools.ended(tool)
            } ?: throw ToolFailedException("no answer in ${timeout.toSeconds()} seconds")
            if (exitCode != 0) {
                val reason = (errors.readText().lines() + output.readText().lines()).firstOrNull { it.isNotBlank() }
                throw ToolFailedException("exit code $exitCode" + reason?.let { ": ${it.trim()}" }.orEmpty(), exitCode)
            }
            output.readText()
        }
    }

    private fun ProcessControl.start(command: List<String>, files: OutputFiles) =
        try {
            start(command, System.getenv(), files)
        } catch (failure: CannotRunException) {
            throw ToolFailedException("it did not start: ${failure.message}")
        }
}

/** Starts a command that stays when this process and everything in its session are stopped, without its open files. Returns its pid. */
internal fun startDetached(command: List<String>, log: Path): Long {
    if (File.separatorChar != '/') {
        return ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start().pid()
    }
    val script = "log=$1; shift; exec \"$@\" > \"\$log\" 2>&1 < /dev/null"
    val nowhere = Path("/dev/null")
    return toolControl().start(listOf("/bin/sh", "-c", script, "sh", "$log") + command, System.getenv(), OutputFiles(nowhere, nowhere)).pid
}
