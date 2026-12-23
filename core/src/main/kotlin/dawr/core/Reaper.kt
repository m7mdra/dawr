package dawr.core

import java.sql.Connection
import java.time.Duration

/** How long a ticket stays without a running wait, and a granted lease without being collected. */
const val GRACE_SECS = 120L

private const val KEPT_SECS = 30L * 24 * 60 * 60

/** Ends the leases and cancels the tickets that nobody uses any more, and stops the commands that nobody watches. */
fun Ledger.reap(now: Long) {
    deleteOldEvents(now)
    endUnused(now)
    val abandoned = read { abandonedCommands(it) }
    abandoned.forEach { command ->
        val result = stopAbandoned(command) ?: return@forEach
        val end = { write { db -> markEnded(db, command, result, now) }; Unit }
        if (command.isBoot) end() else clearAfter(command, now, Duration.ZERO, end)
    }
    if (abandoned.isNotEmpty()) endUnused(now)
    // Another process may clear one of the devices, and that one ends its lease then.
    read(::unfinishedLeases).forEach { finish(it.id, now, Duration.ZERO) }
}

/** Dawr reads the events of a lease that is active and of a ticket that waits, so these stay. */
private fun Ledger.deleteOldEvents(now: Long) {
    val end = now - KEPT_SECS
    val oldest = read { db -> db.query("SELECT ts FROM events ORDER BY id LIMIT 1") { it.getLong("ts") } }.firstOrNull() ?: return
    if (oldest >= end) return
    val old = "ts < ? AND (lease_id IS NULL OR lease_id NOT IN (SELECT id FROM leases WHERE ended_at IS NULL)) " +
        "AND (ticket_id IS NULL OR ticket_id NOT IN (SELECT id FROM tickets WHERE status = 'waiting'))"
    if (read { db -> db.query("SELECT id FROM events WHERE $old LIMIT 1", end) { it.getLong("id") } }.isEmpty()) return
    write { it.execute("DELETE FROM events WHERE $old", end) }
}

/** This is quick. What takes seconds comes after it. */
internal fun Ledger.endUnused(now: Long) {
    if (read { unusedLeases(it, now).isEmpty() && abandonedTickets(it, now).isEmpty() }) return
    write { db ->
        unusedLeases(db, now).forEach { (lease, reason) -> end(db, lease, reason, now) }
        abandonedTickets(db, now).forEach { cancel(db, it, "no `dawr wait` ran for ${GRACE_SECS}s", now) }
    }
}

/** Each lease with the reason to end it. A lease whose command runs is in use, whatever the clock says. */
internal fun unusedLeases(db: Connection, now: Long): List<Pair<Lease, String>> = activeLeases(db).filterNot { it.ending }.mapNotNull { lease ->
    when {
        lease.boundPid != null && !isAlive(lease.boundPid) -> lease to "owner_dead"
        lease.expiresAt != null && now >= lease.expiresAt -> lease to "expired"
        lease.running -> null
        !lease.confirmed -> if (now - lease.grantedAt >= GRACE_SECS) lease to "unclaimed" else null
        lease.idleSecs != null && now - lease.lastActivity >= lease.idleSecs -> lease to "idle_expired"
        else -> null
    }
}

/** While the computer sleeps a wait is not seen, but its process stays alive. A person waits without a process. */
private fun abandonedTickets(db: Connection, now: Long): List<Ticket> {
    val silent = db.query("SELECT id, waiter_pid FROM tickets WHERE status = 'waiting' AND owner_kind <> 'human' AND coalesce(waiter_seen, created_at) <= ?", now - GRACE_SECS) {
        it.getLong("id") to it.longOrNull("waiter_pid")
    }.toMap()
    return waitingTickets(db).filter { it.id in silent && !isAlive(silent[it.id]) }
}

private fun isAlive(pid: Long?) = pid != null && ProcessHandle.of(pid).map { it.isAlive }.orElse(false)
