package dawr.core

import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/** Process control without process groups. It knows only the children that are still linked to the command. */
internal class JavaProcesses : ProcessControl {
    private val started = ConcurrentHashMap<Long, Process>()

    override fun start(command: List<String>, env: Map<String, String>): ProcessRef {
        val builder = ProcessBuilder(command).inheritIO()
        builder.environment().run { clear(); putAll(env) }
        val process = try {
            builder.start()
        } catch (failure: IOException) {
            throw CannotRunException("Cannot run ${command.first()}: ${failure.message}", 127)
        }
        started[process.pid()] = process
        return refOf(process.pid())
    }

    override fun waitFor(process: ProcessRef, limit: Duration): Int? {
        val child = started.getValue(process.pid)
        return if (child.waitFor(limit)) child.exitValue() else null
    }

    override fun isAlive(process: ProcessRef) = handleOf(process) != null

    override fun parentOf(process: ProcessRef): Long? = parentOf(process.pid)

    override fun stop(process: ProcessRef, grace: Duration) {
        val leader = handleOf(process) ?: return
        val tree = leader.descendants().toList() + leader
        tree.forEach { it.destroy() }
        if (!waitUntil(grace) { tree.none { it.isAlive } }) tree.forEach { it.destroyForcibly() }
        waitUntil(KILL_WAIT) { tree.none { it.isAlive } }
    }
}

internal val KILL_WAIT: Duration = Duration.ofSeconds(2)

internal fun refOf(pid: Long) =
    ProcessRef(pid, ProcessHandle.of(pid).flatMap { it.info().startInstant() }.map { it.toEpochMilli() }.orElseGet(System::currentTimeMillis))

internal fun parentOf(pid: Long): Long? = ProcessHandle.of(pid).flatMap { it.parent() }.map { it.pid() }.orElse(null)

/** Null when the process has gone, also when another one has its pid now. */
internal fun handleOf(process: ProcessRef): ProcessHandle? =
    ProcessHandle.of(process.pid).filter { it.isAlive && startedAt(it, process.startedAt) }.orElse(null)

/** Linux derives the start time from the clock, so two processes can read slightly different ones. */
private fun startedAt(handle: ProcessHandle, millis: Long) =
    handle.info().startInstant().map { Math.abs(it.toEpochMilli() - millis) < 2_000 }.orElse(true)

/** False when [condition] does not come true in time. */
internal fun waitUntil(limit: Duration, condition: () -> Boolean): Boolean {
    val deadline = System.nanoTime() + limit.toNanos()
    while (!condition()) {
        if (System.nanoTime() > deadline) return false
        Thread.sleep(20)
    }
    return true
}
