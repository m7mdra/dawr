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
 * Process control for macOS and Linux. A command gets its own session, and everything it starts stays in there, also in
 * another process group and after its parent has exited. Only a service leaves it on purpose. A command that reads from
 * a terminal has to stay in the session of the terminal, so it gets no [session] of its own.
 */
internal class PosixProcesses(private val session: () -> Boolean = { !Posix.isTerminal(0) }) : ProcessControl {
    private val exitCodes = ConcurrentHashMap<Long, CompletableFuture<Int>>()
    private val trees = ConcurrentHashMap<Long, ProcessTree>()

    override fun start(command: List<String>, env: Map<String, String>, files: OutputFiles?, held: Boolean): ProcessRef {
        val ownSession = session()
        val (pid, error) = Posix.spawn(command, env.map { (name, value) -> "$name=$value" }, ownSession, files, held)
        if (error == 0) {
            val process = refOf(pid.toLong())
            if (!ownSession) trees[process.pid] = treeOf(process)
            return process.also(::collectExitCode)
        }
        val reason = if (error == Posix.ENOENT) "there is no such command" else Posix.message(error)
        throw CannotRunException("Cannot run ${command.first()}: $reason.", if (error == Posix.ENOENT) 127 else 126)
    }

    override fun resume(process: ProcessRef) = Posix.kill(process.pid, Posix.SIGCONT)

    /** Until someone does this, a command that has exited still looks like a running one. */
    private fun collectExitCode(process: ProcessRef) {
        val exitCode = CompletableFuture<Int>().also { exitCodes[process.pid] = it }
        thread(isDaemon = true, name = "wait for ${process.pid}") {
            val status = Posix.wait(process.pid.toInt())
            val signal = status and 0x7f
            exitCode.complete(if (signal == 0) status shr 8 and 0xff else 128 + signal)
        }
    }

    /** Everything that belongs to the command and still runs. */
    private fun running(process: ProcessRef) = inSession(process).ifEmpty { treeOf(process).alive() }

    /** During a look a process can start a child and exit, and then the look sees neither. Only a second empty one counts. */
    private fun inSession(process: ProcessRef) = lookInSession(process).ifEmpty { lookInSession(process) }

    /** A pid is not used again while a session has it, so only a leader can show that the session is another one. */
    private fun lookInSession(process: ProcessRef): List<ProcessRef> {
        // One question, because the leader can go away between two.
        val leaderStart = startOf(process.pid)
        val ours = if (leaderStart != null) isStartOf(process, leaderStart) else process.pid > 1 && process.startedAt >= bootedAt
        if (!ours) return emptyList()
        return ProcessHandle.allProcesses().filter { Posix.session(it.pid()) == process.pid }.map { refOf(it.pid()) }.toList()
    }

    /** For a command in the session of the terminal. A service that detached itself has left that. */
    private fun treeOf(process: ProcessRef) = trees[process.pid] ?: Posix.session(process.pid).let { ours -> ProcessTree(process) { Posix.session(it) == ours } }

    override fun waitFor(process: ProcessRef, limit: Duration): Int? {
        trees[process.pid]?.alive()
        return try {
            exitCodes.getValue(process.pid).get(limit.toMillis(), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            null
        }
    }

    override fun isAlive(process: ProcessRef) = running(process).isNotEmpty()

    override fun parentOf(process: ProcessRef): Long? = parentOf(process.pid)

    override fun stop(process: ProcessRef, grace: Duration): ProcessRef? {
        if (!isAlive(process)) return null
        send(process, SIGTERM)
        // A stopped process gets the request only when it goes on.
        send(process, Posix.SIGCONT)
        if (waitUntil(grace) { !isAlive(process) }) return null
        waitUntil(KILL_WAIT) {
            send(process, SIGKILL)
            !isAlive(process)
        }
        return if (inSession(process).isNotEmpty()) process else treeOf(process).alive().firstOrNull()
    }

    /** The group of the command gets the signal at once, so a shell in it cannot go on with its next command. */
    private fun send(process: ProcessRef, signal: Int) {
        val (inGroup, others) = running(process).partition { Posix.group(it.pid) == process.pid }
        if (inGroup.isNotEmpty()) Posix.kill(-process.pid, signal)
        others.forEach { Posix.kill(it.pid, signal) }
    }

    private companion object {
        const val SIGKILL = 9
        const val SIGTERM = 15

        val bootedAt: Long = ProcessHandle.of(1).flatMap { it.info().startInstant() }.orElse(Instant.EPOCH).toEpochMilli()
    }
}

/** The system calls that Java has no API for. */
private object Posix {
    const val ENOENT = 2
    private const val EINTR = 4
    private const val SETSIGMASK = 8
    private const val READ_ONLY = 0
    private const val WRITE_ONLY = 1
    private const val CLOSE_OTHER_FILES = 0x4000
    private const val START_SUSPENDED = 0x80
    private const val LINUX_SIGSTOP = 19

    private val linux = System.getProperty("os.name") == "Linux"
    private val SETSID = if (linux) 0x80 else 0x400
    val SIGCONT = if (linux) 18 else 19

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
    private val filesInit by lazy { find("posix_spawn_file_actions_init", ADDRESS) }
    private val filesDestroy by lazy { find("posix_spawn_file_actions_destroy", ADDRESS) }
    private val filesOpen by lazy { find("posix_spawn_file_actions_addopen", ADDRESS, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT) }
    /** Linux has this instead of a flag, and older systems do not have it. */
    private val filesCloseFrom by lazy {
        linker.defaultLookup().find("posix_spawn_file_actions_addclosefrom_np").map { linker.downcallHandle(it, FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT)) }.orElse(null)
    }
    private val spawnp by lazy { find("posix_spawnp", ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS) }
    private val waitpid by lazy { findWithErrno("waitpid", JAVA_INT, ADDRESS, JAVA_INT) }
    private val kill by lazy { find("kill", JAVA_INT, JAVA_INT) }
    private val isatty by lazy { find("isatty", JAVA_INT) }
    private val getsid by lazy { find("getsid", JAVA_INT) }
    private val getpgid by lazy { find("getpgid", JAVA_INT) }

    /** Returns the pid and an error number, which is 0 when the command runs or is [held]. */
    fun spawn(command: List<String>, env: List<String>, ownSession: Boolean, files: OutputFiles?, held: Boolean): Pair<Int, Int> = Arena.ofConfined().use { arena ->
        // Large enough for the types of both systems.
        val attributes = arena.allocate(512, 16)
        val opened = arena.allocate(512, 16)
        val noSignals = arena.allocate(128, 16)
        val pid = arena.allocate(JAVA_INT)
        attrInit.invokeWithArguments(attributes)
        filesInit.invokeWithArguments(opened)
        try {
            if (files != null) {
                filesOpen.invokeWithArguments(opened, 0, arena.allocateFrom("/dev/null"), READ_ONLY, 0)
                filesOpen.invokeWithArguments(opened, 1, arena.allocateFrom("${files.output}"), WRITE_ONLY, 0)
                filesOpen.invokeWithArguments(opened, 2, arena.allocateFrom("${files.errors}"), WRITE_ONLY, 0)
                if (linux) filesCloseFrom?.invokeWithArguments(opened, 3)
            }
            // The JVM blocks some signals, and a command would inherit that.
            attrMask.invokeWithArguments(attributes, noSignals)
            val flags = SETSIGMASK or (if (ownSession) SETSID else 0) or (if (files != null && !linux) CLOSE_OTHER_FILES else 0) or
                (if (held && !linux) START_SUSPENDED else 0)
            attrFlags.invokeWithArguments(attributes, flags.toShort())
            // Linux cannot start a held process. The first call of a function takes some milliseconds, so it comes before the start.
            if (held && linux) kill(ProcessHandle.current().pid(), 0)
            val error = spawnp.invokeWithArguments(
                pid, arena.allocateFrom(command.first()), opened, attributes, strings(arena, command), strings(arena, env),
            ) as Int
            if (held && linux && error == 0) kill(pid.get(JAVA_INT, 0).toLong(), LINUX_SIGSTOP)
            pid.get(JAVA_INT, 0) to error
        } finally {
            filesDestroy.invokeWithArguments(opened)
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

    /** A negative [pid] means the group with that id. */
    fun kill(pid: Long, signal: Int) {
        kill.invokeWithArguments(pid.toInt(), signal)
    }

    /** The id of the session that a process is in, or -1 when it has gone. */
    fun session(pid: Long) = (getsid.invokeWithArguments(pid.toInt()) as Int).toLong()

    fun group(pid: Long) = (getpgid.invokeWithArguments(pid.toInt()) as Int).toLong()

    fun isTerminal(file: Int) = isatty.invokeWithArguments(file) as Int == 1

    fun message(error: Int) = if (error == 13) "permission denied" else "error $error"
}
