package dawr.core

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_SHORT
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

/**
 * Process control for macOS and Linux. The pid of a command is also the id of its process group. A command that reads
 * from a terminal has to stay in the group of the terminal, so it gets no [group] of its own.
 */
internal class PosixProcesses(private val group: () -> Boolean = { !Posix.isTerminal(0) }) : ProcessControl {
    private val exitCodes = ConcurrentHashMap<Long, CompletableFuture<Int>>()
    private val trees = ConcurrentHashMap<Long, ProcessTree>()

    override fun start(command: List<String>, env: Map<String, String>): ProcessRef {
        val ownGroup = group()
        val (pid, error) = Posix.spawn(command, env.map { (name, value) -> "$name=$value" }, ownGroup)
        if (error == 0) {
            val process = refOf(pid.toLong())
            if (!ownGroup) trees[process.pid] = treeOf(process)
            return process.also(::collectExitCode)
        }
        val reason = if (error == Posix.ENOENT) "there is no such command" else Posix.message(error)
        throw CannotRunException("Cannot run ${command.first()}: $reason.", if (error == Posix.ENOENT) 127 else 126)
    }

    /** Until someone does this, a command that has exited still looks like a running one. */
    private fun collectExitCode(process: ProcessRef) {
        val exitCode = CompletableFuture<Int>().also { exitCodes[process.pid] = it }
        thread(isDaemon = true, name = "wait for ${process.pid}") {
            val status = Posix.wait(process.pid.toInt())
            val signal = status and 0x7f
            exitCode.complete(if (signal == 0) status shr 8 and 0xff else 128 + signal)
        }
    }

    /** A service that detached itself has its own session, and does not belong to the command any more. */
    private fun treeOf(process: ProcessRef) = trees[process.pid] ?: Posix.session(process.pid).let { ours -> ProcessTree(process) { Posix.session(it) == ours } }

    override fun waitFor(process: ProcessRef, limit: Duration): Int? {
        trees[process.pid]?.alive()
        return try {
            exitCodes.getValue(process.pid).get(limit.toMillis(), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            null
        }
    }

    override fun isAlive(process: ProcessRef) = groupIsAlive(process) || treeOf(process).alive().isNotEmpty()

    override fun parentOf(process: ProcessRef): Long? = parentOf(process.pid)

    override fun stop(process: ProcessRef, grace: Duration): ProcessRef? {
        val tree = treeOf(process)
        val byGroup = groupIsAlive(process)
        fun left() = if (byGroup) process.takeIf { groupIsAlive(it) } else tree.alive().firstOrNull()
        fun send(signal: Int) = if (byGroup) Posix.kill(-process.pid.toInt(), signal) else tree.alive().forEach { Posix.kill(it.pid.toInt(), signal) }
        if (left() == null) return null
        send(SIGTERM)
        // A stopped process gets the request only when it goes on.
        send(Posix.SIGCONT)
        if (waitUntil(grace) { left() == null }) return null
        send(SIGKILL)
        waitUntil(KILL_WAIT) { left() == null }
        return left()
    }

    /** A pid is not used again while a group has it, so only a leader can show that the group is another one. */
    private fun groupIsAlive(process: ProcessRef): Boolean {
        val leader = ProcessHandle.of(process.pid)
        val ours = if (leader.isPresent) handleOf(process) != null else process.startedAt >= bootedAt
        return ours && Posix.kill(-process.pid.toInt(), 0) != Posix.ESRCH
    }

    private companion object {
        const val SIGKILL = 9
        const val SIGTERM = 15

        val bootedAt: Long = ProcessHandle.of(1).flatMap { it.info().startInstant() }.orElse(Instant.EPOCH).toEpochMilli()
    }
}

/** The system calls that Java has no API for. */
private object Posix {
    const val ESRCH = 3
    const val ENOENT = 2
    private const val EINTR = 4
    private const val SETPGROUP = 2
    private const val SETSIGMASK = 8

    val SIGCONT = if (System.getProperty("os.name") == "Linux") 18 else 19

    private val linker = Linker.nativeLinker()
    private val errno = Linker.Option.captureStateLayout()

    private fun find(name: String, vararg args: MemoryLayout) =
        linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), FunctionDescriptor.of(JAVA_INT, *args))

    private fun findWithErrno(name: String, vararg args: MemoryLayout) =
        linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), FunctionDescriptor.of(JAVA_INT, *args), Linker.Option.captureCallState("errno"))

    private val attrInit by lazy { find("posix_spawnattr_init", ADDRESS) }
    private val attrDestroy by lazy { find("posix_spawnattr_destroy", ADDRESS) }
    private val attrMask by lazy { find("posix_spawnattr_setsigmask", ADDRESS, ADDRESS) }
    private val attrFlags by lazy { find("posix_spawnattr_setflags", ADDRESS, JAVA_SHORT) }
    private val spawnp by lazy { find("posix_spawnp", ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS) }
    private val waitpid by lazy { findWithErrno("waitpid", JAVA_INT, ADDRESS, JAVA_INT) }
    private val kill by lazy { findWithErrno("kill", JAVA_INT, JAVA_INT) }
    private val isatty by lazy { find("isatty", JAVA_INT) }
    private val getsid by lazy { find("getsid", JAVA_INT) }

    /** Returns the pid and an error number, which is 0 when the command runs. */
    fun spawn(command: List<String>, env: List<String>, ownGroup: Boolean): Pair<Int, Int> = Arena.ofConfined().use { arena ->
        // Large enough for the types of both systems.
        val attributes = arena.allocate(512, 16)
        val noSignals = arena.allocate(128, 16)
        val pid = arena.allocate(JAVA_INT)
        attrInit.invokeWithArguments(attributes)
        try {
            // The JVM blocks some signals, and a command would inherit that.
            attrMask.invokeWithArguments(attributes, noSignals)
            attrFlags.invokeWithArguments(attributes, (if (ownGroup) SETPGROUP or SETSIGMASK else SETSIGMASK).toShort())
            val error = spawnp.invokeWithArguments(
                pid, arena.allocateFrom(command.first()), MemorySegment.NULL, attributes, strings(arena, command), strings(arena, env),
            ) as Int
            pid.get(JAVA_INT, 0) to error
        } finally {
            attrDestroy.invokeWithArguments(attributes)
        }
    }

    private fun strings(arena: Arena, values: List<String>): MemorySegment {
        val array = arena.allocate(ADDRESS, values.size + 1L)
        values.forEachIndexed { index, value -> array.setAtIndex(ADDRESS, index.toLong(), arena.allocateFrom(value)) }
        return array
    }

    fun wait(pid: Int): Int = Arena.ofConfined().use { arena ->
        val state = arena.allocate(errno)
        val status = arena.allocate(JAVA_INT)
        while (waitpid.invokeWithArguments(state, pid, status, 0) as Int != pid) {
            check(state.get(JAVA_INT, 0) == EINTR) { "Process $pid is not a child." }
        }
        status.get(JAVA_INT, 0)
    }

    /** Returns 0 or the error number. A negative [pid] means the group with that id. */
    fun kill(pid: Int, signal: Int): Int = Arena.ofConfined().use { arena ->
        val state = arena.allocate(errno)
        if (kill.invokeWithArguments(state, pid, signal) as Int == 0) 0 else state.get(JAVA_INT, 0)
    }

    /** The id of the session that a process is in, or -1 when it has gone. */
    fun session(pid: Long) = getsid.invokeWithArguments(pid.toInt()) as Int

    fun isTerminal(file: Int) = isatty.invokeWithArguments(file) as Int == 1

    fun message(error: Int) = if (error == 13) "permission denied" else "error $error"
}
