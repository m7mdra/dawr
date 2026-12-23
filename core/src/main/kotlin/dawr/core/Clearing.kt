package dawr.core

import java.sql.Connection
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/** What commands of a lease can have left on its [device]. The first of them started at [since]. */
private class Leftovers(val leaseId: Long, val owner: String, val device: Device, val since: Long)

/**
 * Ends a lease that is ending, after its device is clear. Does nothing while a command runs. When another process still
 * clears the device after [patience], the lease stays, and a later [reap] ends it.
 */
internal fun Ledger.finish(leaseId: Long, now: Long, patience: Duration = CLEAR_PATIENCE) {
    val lease = read(::unfinishedLeases).firstOrNull { it.id == leaseId } ?: return
    withDevice(lease.deviceId, patience) {
        // Another process can have ended it while this one waited.
        read { db -> unfinishedLeases(db).firstOrNull { it.id == leaseId }?.let { leftBy(db, it, commandsOf(db, leaseId)) } }?.let { clear(it, now) }
        write { finishEnding(it, leaseId, now) }
    }
}

/** The leases that only wait until their device is clear. */
internal fun unfinishedLeases(db: Connection) = activeLeases(db).filter { it.ending && !it.running }

/**
 * Runs [end], which marks a stopped [command] as ended, after its device is clear. A lease that is ending is cleared later,
 * by [finish]. Does nothing when another process still clears the device after [patience]: the command then counts as one
 * that nobody watches.
 */
internal fun Ledger.clearAfter(command: RunningCommand, now: Long, patience: Duration, end: () -> Unit) {
    val device = read { db -> db.query("SELECT device_id FROM leases WHERE id = ?", command.leaseId) { it.getString("device_id") } }.single()
    withDevice(device, patience) {
        read { leftBy(it, command) }?.let { clear(it, now) }
        end()
    }
}

/** Runs [block] while no other process clears this device or starts a command on it. Returns null when that takes longer than [patience]. */
internal fun <T> Ledger.withDevice(deviceId: String, patience: Duration = CLEAR_PATIENCE, block: () -> T): T? {
    val lock = locks.computeIfAbsent(deviceId) { HomeLock("clear-${HolderKey.hash(it).take(16)}.lock") }
    return if (lock.isHeldByThisThread) null else lock.hold(home, patience, blocked = { null }) { block() }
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

private class PastCommand(val id: Long, val startedAt: Long, val open: Boolean)

/** Without `dawr boot`, which is its own command. */
private fun commandsOf(db: Connection, leaseId: Long): List<PastCommand> =
    db.query("SELECT id, started_at, ended_at FROM execs WHERE lease_id = ? AND exec_pid <> child_pid", leaseId) {
        PastCommand(it.getLong("id"), it.getLong("started_at"), it.longOrNull("ended_at") == null)
    }

internal fun hasRunCommands(db: Connection, leaseId: Long) = commandsOf(db, leaseId).isNotEmpty()

/** Null when the lease is ending, or another command runs on the device too: nothing tells what belongs to which one. */
private fun leftBy(db: Connection, command: RunningCommand): Leftovers? {
    val lease = activeLeases(db).firstOrNull { it.id == command.leaseId && !it.ending } ?: return null
    val open = commandsOf(db, lease.id).filter { it.open }
    return if (open.singleOrNull()?.id == command.id) leftBy(db, lease, open) else null
}

private fun leftBy(db: Connection, lease: Lease, commands: List<PastCommand>): Leftovers? {
    val device = devices(db).first { it.id == lease.deviceId }
    if (device.state == DeviceState.SHUTDOWN) return null
    return commands.minOfOrNull { it.startedAt }?.let { Leftovers(lease.id, lease.owner, device, it) }
}

/** One for each device, so a device that hangs holds up nobody else. */
private val locks = ConcurrentHashMap<String, HomeLock>()
internal val CLEAR_PATIENCE: Duration = Duration.ofSeconds(60)
