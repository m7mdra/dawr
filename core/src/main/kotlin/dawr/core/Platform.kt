package dawr.core

import java.nio.file.Path
import java.time.Duration
import java.time.Instant

/** Finds the devices of some [kinds]. A provider that cannot run on this machine is skipped. */
interface DeviceProvider {
    val name: String
    val kinds: Set<DeviceKind>
    fun isAvailable(): Boolean
    fun discover(): Discovery

    /** Asks whether the device is online now, and still has its native id. */
    fun isAtItsAddress(device: Device): Boolean =
        discover().devices.any { it.id == device.id && it.nativeId == device.nativeId && it.state == DeviceState.ONLINE }

    /**
     * Starts a device that is shut down, without waiting for it. The device outlives this process. What it prints goes
     * to [log]. Returns the pid of the process that is the device, or null when there is none.
     */
    fun boot(device: Device, log: Path): Long? = throw UnsupportedOperationException("$name cannot start a device.")

    /**
     * Ends what runs on the device itself since [since], and returns the names of it. The apps on it stay installed.
     * Throws a [ToolFailedException][dawr.core.discovery.ToolFailedException] when the device does not answer.
     */
    fun clear(device: Device, since: Instant): List<String> = emptyList()

    /** True when a device that was started can be used. */
    fun isReady(device: Device): Boolean = true
}

/** A running command. The start time tells it apart from a later process with the same pid. */
data class ProcessRef(val pid: Long, val startedAt: Long)

/** [exitCode] is the one that a shell gives: 127 when there is no such command, 126 when it cannot run. */
class CannotRunException(message: String, val exitCode: Int) : Exception(message)

/** Two files that exist. */
class OutputFiles(val output: Path, val errors: Path)

interface ProcessControl {
    /**
     * Starts a command with the input, output and errors of this process. Where there are sessions it gets
     * its own, so [stop] reaches everything it starts. With [files] it reads nothing, writes there, and gets no other
     * open file of this process. A [held] command waits for [resume]: on macOS from its start, on Linux from a
     * moment after it, and on Windows not at all.
     */
    fun start(command: List<String>, env: Map<String, String>, files: OutputFiles? = null, held: Boolean = false): ProcessRef

    /** Lets a held command go on. */
    fun resume(process: ProcessRef)

    /**
     * The exit code of a command that this object started, or null when it still runs after [limit].
     * A command that a signal ended gives 128 plus the signal.
     */
    fun waitFor(process: ProcessRef, limit: Duration = Duration.ofDays(365)): Int?

    /** True while the command, or something else that belongs to it, runs. */
    fun isAlive(process: ProcessRef): Boolean

    /** The process that watches the command. Null when the command itself has exited. */
    fun parentOf(process: ProcessRef): Long?

    /**
     * Asks the command and what it started to stop, and kills what is left after [grace].
     * Returns null when all of it is gone, or a process that still runs.
     */
    fun stop(process: ProcessRef, grace: Duration): ProcessRef?
}

fun processControl(): ProcessControl = if (windows) JavaProcesses() else PosixProcesses()

/** For the tools that Dawr itself runs. They are never part of the terminal. */
internal fun toolControl(): ProcessControl = if (windows) JavaProcesses() else PosixProcesses { true }

private val windows = System.getProperty("os.name").startsWith("Windows")

interface LoginItem {
    fun isEnabled(): Boolean
    fun setEnabled(enabled: Boolean)
}
