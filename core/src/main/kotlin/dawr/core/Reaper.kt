package dawr.core

import java.sql.Connection

/** How long a ticket stays without a running wait, and a granted lease without being collected. */
const val GRACE_SECS = 120L

/** Ends the leases and cancels the tickets that nobody uses any more, and stops the commands that nobody watches. */
fun Ledger.reap(now: Long) {
    val abandoned = read { abandonedCommands(it) }
    if (abandoned.isEmpty() && read { unusedLeases(it, now).isEmpty() && abandonedTickets(it, now).isEmpty() }) return
    // Stopping takes seconds, so it comes before the transaction.
    val stopped = abandoned.mapNotNull { command -> stopAbandoned(command)?.let { command to it } }
    stopped.forEach { (command, result) ->
        clearBefore(now, { listOfNotNull(leftoversOf(it, command, stopped = !command.isBoot)) }) {
            write { db -> if (markEnded(db, command, result, now)) finishEnding(db, command.leaseId, now) }
        }
    }
    clearBefore(now, { db -> unusedLeases(db, now).mapNotNull { (lease, _) -> leftoversOf(db, lease.id) } }) {
        write { db ->
            unusedLeases(db, now).forEach { (lease, reason) -> end(db, lease, reason, now) }
            abandonedTickets(db, now).forEach { cancel(db, it, "no `dawr wait` ran for ${GRACE_SECS}s", now) }
        }
    }
}

/** Each lease with the reason to end it. A lease whose command runs is in use, whatever the clock says. */
private fun unusedLeases(db: Connection, now: Long): List<Pair<Lease, String>> = activeLeases(db).filterNot { it.ending }.mapNotNull { lease ->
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
