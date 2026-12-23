package dawr.core

import java.sql.Connection
import java.time.Duration
import java.time.Instant

/** What the commands of a lease can have left on its [device]. The first of them started at [since]. */
internal class Leftovers(val leaseId: Long, val owner: String, val device: Device, val since: Long)

/**
 * Clears the devices of the [leftovers] and runs [end], which gives them free. One process at a time does this and looks
 * again first, so a slow one never clears the device of the next holder.
 */
internal fun <T> Ledger.clearBefore(now: Long, leftovers: (Connection) -> List<Leftovers>, end: () -> T): T {
    if (clearLock.isHeldByThisThread || read(leftovers).isEmpty()) return end()
    return clearLock.hold(home, CLEAR_PATIENCE, blocked = end) {
        read(leftovers).forEach { clear(it, now) }
        end()
    }
}

private fun Ledger.clear(left: Leftovers, now: Long) {
    val provider = providers.firstOrNull { left.device.kind in it.kinds } ?: return
    val (type, detail) = try {
        "cleared" to provider.clear(left.device, Instant.ofEpochSecond(left.since)).ifEmpty { return }.joinToString(", ")
    } catch (failure: Exception) {
        "not_cleared" to failure.message
    }
    write { it.record(Event(now, type, left.device.id, left.leaseId, owner = left.owner, detail = detail)) }
}

/** Null while a command runs on the lease, and when none has run. */
internal fun leftoversOf(db: Connection, leaseId: Long): Leftovers? = leftovers(db, leaseId, stopped = null)

/** For a [command] that is about to be marked as ended. When its lease goes on, only a [stopped] one is cleared. */
internal fun leftoversOf(db: Connection, command: RunningCommand, stopped: Boolean): Leftovers? = leftovers(db, command.leaseId, command, stopped)

private fun leftovers(db: Connection, leaseId: Long, over: RunningCommand? = null, stopped: Boolean?): Leftovers? {
    val lease = activeLeases(db).firstOrNull { it.id == leaseId } ?: return null
    val device = devices(db).first { it.id == lease.deviceId }
    if (device.state == DeviceState.SHUTDOWN) return null
    val commands = db.query("SELECT id, started_at, ended_at FROM execs WHERE lease_id = ? AND exec_pid <> child_pid", leaseId) {
        Triple(it.getLong("id"), it.getLong("started_at"), it.longOrNull("ended_at") == null)
    }
    if (commands.filter { it.third }.map { it.first } != listOfNotNull(over?.id)) return null
    val left = if (over == null || lease.ending) commands else commands.filter { stopped == true && it.first == over.id }
    return left.minOfOrNull { it.second }?.let { Leftovers(leaseId, lease.owner, device, it) }
}

private val clearLock = HomeLock("clear.lock")
private val CLEAR_PATIENCE: Duration = Duration.ofSeconds(60)
