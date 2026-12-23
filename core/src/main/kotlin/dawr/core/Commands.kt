package dawr.core

import java.sql.Connection
import java.time.Duration

/** How long a command has to stop before it is killed. */
val STOP_GRACE: Duration = Duration.ofSeconds(5)

/** A command that `dawr exec` runs on a lease, or a `dawr boot`, which is its own [process]. */
class RunningCommand internal constructor(internal val id: Long, val leaseId: Long, val process: ProcessRef, internal val isBoot: Boolean = false)

private val processes = processControl()

/** The lease that [key] opens, and its device. */
fun Ledger.held(key: HolderKey, now: Long): ListedDevice = asHolder(key, now) { db, lease ->
    ListedDevice(devices(db).first { it.id == lease.deviceId }, lease)
}

/** Writes a line of the holder to the event log, also while the last command of an ending lease runs. It is not use of the device. */
fun Ledger.note(key: HolderKey, text: String, now: Long) = asHolder(key, now, mayBeEnding = true) { db, lease ->
    db.record(Event(now, "note", lease.deviceId, lease.id, owner = lease.owner, detail = forLog(text)))
}

/**
 * Runs [start] while nobody else can change the lease, so a command never starts on a lease that has just ended.
 * [start] returns a held command. It goes on when the ledger has it, because nobody would stop one that is not in there.
 * [line] is the command for the event log.
 */
fun Ledger.startCommand(key: HolderKey, line: String, now: Long, start: () -> ProcessRef): RunningCommand {
    val device = held(key, now).device.id
    var started: ProcessRef? = null
    try {
        val command = withDevice(device) {
            asHolder(key, now) { db, lease -> record(db, lease, start().also { started = it }, line, now) }
        } ?: throw CannotRunException("$device does not answer. Dawr still clears it of an earlier command.", ExitCode.NO_MATCH.code)
        processes.resume(command.process)
        return command
    } catch (failure: Throwable) {
        started?.let { processes.stop(it, STOP_GRACE) }
        throw failure
    }
}

/** Marks the lease as in use while this process starts its device. */
fun Ledger.startBoot(key: HolderKey, now: Long): RunningCommand =
    asHolder(key, now) { db, lease -> record(db, lease, refOf(ProcessHandle.current().pid()), "dawr boot", now) }

private fun record(db: Connection, lease: Lease, process: ProcessRef, line: String, now: Long): RunningCommand {
    val id = db.query(
        "INSERT INTO execs(lease_id, exec_pid, child_pid, child_start, started_at) VALUES (?, ?, ?, ?, ?) RETURNING id",
        lease.id, ProcessHandle.current().pid(), process.pid, process.startedAt, now,
    ) { it.getLong("id") }.single()
    touch(db, lease.id, now)
    db.record(Event(now, "exec", lease.deviceId, lease.id, owner = lease.owner, detail = forLog(line)))
    return RunningCommand(id, lease.id, process)
}

/** Counts as activity on the lease. */
fun Ledger.beat(command: RunningCommand, now: Long) = write { db -> touch(db, command.leaseId, now) }

/** Why the command has to stop. Null while it may go on, which it also may after a release. */
fun Ledger.lossOf(command: RunningCommand): String? = read { db ->
    db.query("SELECT ended_at, end_reason, end_message FROM leases WHERE id = ?", command.leaseId) {
        val reason = it.getString("end_reason")
        val mayFinish = reason == null || it.longOrNull("ended_at") == null && reason in FINISH_FIRST
        if (mayFinish) null else ending(reason, it.getString("end_message"))
    }.single()
}

/**
 * Stops the command and what it started. False when something still runs: the ledger then follows that process, so the
 * device stays held until it is gone.
 */
fun Ledger.stopCommand(command: RunningCommand, control: ProcessControl = processes): Boolean {
    val left = control.stop(command.process, STOP_GRACE) ?: return true
    write { it.execute("UPDATE execs SET child_pid = ?, child_start = ? WHERE id = ?", left.pid, left.startedAt, command.id) }
    return false
}

/**
 * [result] says how the command ended. The idle time of the lease starts now. When Dawr [stopped] the command, what it
 * left on the device ends as well.
 */
fun Ledger.endCommand(command: RunningCommand, result: String, now: Long, stopped: Boolean = false) {
    val end = { write { db -> if (markEnded(db, command, result, now)) touch(db, command.leaseId, now) } }
    if (stopped) clearAfter(command, now, CLEAR_PATIENCE, end) else end()
    finish(command.leaseId, now)
}

/** True while the reason of an ending lease lets its command finish. */
internal fun mayFinish(db: Connection, leaseId: Long) =
    db.query("SELECT end_reason FROM leases WHERE id = ?", leaseId) { it.getString("end_reason") }.single() in FINISH_FIRST

/** With these reasons a running command may finish. */
private val FINISH_FIRST = setOf("released", "owner_dead")

/** Commands whose `dawr exec` or `dawr boot` died. */
internal fun abandonedCommands(db: Connection): List<RunningCommand> =
    db.query("SELECT * FROM execs WHERE ended_at IS NULL") {
        val process = ProcessRef(it.getLong("child_pid"), it.getLong("child_start"))
        val exec = it.getLong("exec_pid")
        RunningCommand(it.getLong("id"), it.getLong("lease_id"), process, isBoot = exec == process.pid) to exec
    }.filterNot { (command, exec) -> isWatched(command, exec) }.map { (command, _) -> command }

/**
 * True while the `dawr exec` with the pid [exec] lives. A later process with that pid started after the command. The
 * parent settles it when the clock was changed, and the start time when a debugger has become the parent.
 */
private fun isWatched(command: RunningCommand, exec: Long): Boolean =
    processes.parentOf(command.process) == exec ||
        ProcessHandle.of(exec).filter { it.isAlive }.flatMap { it.info().startInstant() }
            .map { it.toEpochMilli() <= command.process.startedAt }.orElse(false)

/** Stops the command. Returns what to log about it, or null when something of it still runs. */
internal fun Ledger.stopAbandoned(command: RunningCommand): String? = when {
    // What runs in its session is not its own: the caller put it there.
    command.isBoot -> "its `dawr boot` died"
    !processes.isAlive(command.process) -> "its `dawr exec` died"
    else -> "stopped, because its `dawr exec` died".takeIf { stopCommand(command) }
}

/** False when it was marked before. */
internal fun markEnded(db: Connection, command: RunningCommand, result: String, now: Long): Boolean {
    val startedAt = db.query("UPDATE execs SET ended_at = ? WHERE id = ? AND ended_at IS NULL RETURNING started_at", now, command.id) { it.getLong("started_at") }
        .firstOrNull() ?: return false
    val (device, owner) = db.query("SELECT device_id, owner FROM leases WHERE id = ?", command.leaseId) { it.getString("device_id") to it.getString("owner") }.single()
    val detail = "$result (${duration(now - startedAt)}) ${shorten(lineOf(db, command), SHOWN_CHARS)}"
    db.record(Event(now, "exec_ended", device, command.leaseId, owner = owner, detail = detail))
    return true
}

/** Each command has its own event, in the same order. */
private fun lineOf(db: Connection, command: RunningCommand): String {
    val before = db.query("SELECT count(*) AS before FROM execs WHERE lease_id = ? AND id < ?", command.leaseId, command.id) { it.getInt("before") }.single()
    return db.query("SELECT detail FROM events WHERE lease_id = ? AND type = 'exec' ORDER BY id LIMIT 1 OFFSET ?", command.leaseId, before) { it.getString("detail") }.single()
}

private fun touch(db: Connection, leaseId: Long, now: Long) =
    db.execute("UPDATE leases SET last_activity = ? WHERE id = ? AND ended_at IS NULL", now, leaseId)

private const val LOGGED_CHARS = 500
private const val SHOWN_CHARS = 100
private val secret = Regex("(?<!\\d)(\\d+)-[a-z0-9]{8}(?![a-z0-9])")

/** Without the secrets of leases and tickets, because every agent can read the events. */
internal fun forLog(line: String) = shorten(hideSecrets(line), LOGGED_CHARS)

internal fun hideSecrets(line: String) = secret.replace(line, "$1-***")

internal fun shorten(line: String, length: Int) = if (line.length > length) line.take(length) + "..." else line
