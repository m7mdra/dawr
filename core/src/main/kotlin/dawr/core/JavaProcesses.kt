package dawr.core

import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/** Process control without sessions. It knows only the children that are still linked to the command. */
internal class JavaProcesses : ProcessControl {
    private val started = ConcurrentHashMap<Long, Process>()
    private val trees = ConcurrentHashMap<Long, ProcessTree>()

    override fun start(command: List<String>, env: Map<String, String>, files: OutputFiles?, held: Boolean): ProcessRef {
        val builder = ProcessBuilder(command)
        if (files == null) builder.inheritIO() else builder.redirectOutput(files.output.toFile()).redirectError(files.errors.toFile())
        builder.environment().run { clear(); putAll(env) }
        val process = try {
            builder.start().also { if (files != null) it.outputStream.close() }
        } catch (failure: IOException) {
            throw CannotRunException("Cannot run ${command.first()}: ${failure.message}", 127)
        }
        started[process.pid()] = process
        return refOf(process.pid()).also { trees[it.pid] = ProcessTree(it) }
    }

    override fun resume(process: ProcessRef) {}

    private fun treeOf(process: ProcessRef) = trees[process.pid] ?: ProcessTree(process)

    override fun waitFor(process: ProcessRef, limit: Duration): Int? {
        trees[process.pid]?.alive()
        val child = started.getValue(process.pid)
        return if (child.waitFor(limit)) child.exitValue() else null
    }

    override fun isAlive(process: ProcessRef) = treeOf(process).alive().isNotEmpty()

    override fun parentOf(process: ProcessRef): Long? = parentOf(process.pid)

    override fun stop(process: ProcessRef, grace: Duration): ProcessRef? {
        val tree = treeOf(process)
        tree.alive().mapNotNull(::handleOf).forEach { it.destroy() }
        if (waitUntil(grace) { tree.alive().isEmpty() }) return null
        tree.alive().mapNotNull(::handleOf).forEach { it.destroyForcibly() }
        waitUntil(KILL_WAIT) { tree.alive().isEmpty() }
        return tree.alive().firstOrNull()
    }
}

internal val KILL_WAIT: Duration = Duration.ofSeconds(2)

internal fun refOf(pid: Long) =
    ProcessRef(pid, startOf(pid) ?: System.currentTimeMillis())

/** Null when there is no such process. */
internal fun startOf(pid: Long): Long? = ProcessHandle.of(pid).flatMap { it.info().startInstant() }.map { it.toEpochMilli() }.orElse(null)

internal fun parentOf(pid: Long): Long? = ProcessHandle.of(pid).flatMap { it.parent() }.map { it.pid() }.orElse(null)

/** Null when the process has gone, also when another one has its pid now. */
internal fun handleOf(process: ProcessRef): ProcessHandle? =
    ProcessHandle.of(process.pid)
        .filter { handle -> handle.isAlive && handle.info().startInstant().map { isStartOf(process, it.toEpochMilli()) }.orElse(true) }
        .orElse(null)

/** Linux derives the start time from the clock, so two reads can differ slightly. */
internal fun isStartOf(process: ProcessRef, millis: Long) = Math.abs(millis - process.startedAt) < 2_000

/** False when [condition] does not come true in time. */
internal fun waitUntil(limit: Duration, condition: () -> Boolean): Boolean {
    val deadline = System.nanoTime() + limit.toNanos()
    while (!condition()) {
        if (System.nanoTime() > deadline) return false
        Thread.sleep(20)
    }
    return true
}
