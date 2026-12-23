package dawr.core

import kotlinx.serialization.json.Json
import java.sql.Connection

class UnknownTicketException(message: String) : Exception(message)

/** What a wait finds when it checks its ticket. */
sealed interface Turn {
    class Granted(val lease: ClaimResult.Granted) : Turn

    /**
     * [position] counts only the tickets that fit the same devices.
     * [first] is true when no earlier ticket has a running wait, so this one keeps looking for devices.
     * [leases] are the active leases. When one of them ends, a device may be free. [request] is what this ticket has asked
     * the holder, with the answer, or a no to somebody else that also counts for it. [fresh] is true when nobody has waited
     * for this ticket before.
     */
    class Waiting(val position: Int, val first: Boolean, val leases: Set<Long>, val request: Request?, val fresh: Boolean) : Turn
}

/**
 * Gives each free device to the first ticket that it fits. [answered] holds the ids that the last look found. An agent
 * has to collect its lease, and a person has it at once.
 */
fun Ledger.grantQueue(answered: Set<String>, now: Long) {
    if (read { waitingTickets(it) }.isEmpty()) return
    write { db -> grantQueue(db, answered, now) }
}

internal fun grantQueue(db: Connection, answered: Set<String>, now: Long) = waitingTickets(db).forEach { ticket ->
    val device = Matches(db, ticket.wants, answered).free ?: return@forEach
    val lease = db.query(
        """
        INSERT INTO leases(device_id, owner, owner_kind, purpose, granted_at, confirmed_at, last_activity, idle_secs)
        SELECT ?, owner, owner_kind, purpose, ?, iif(owner_kind = 'human', ?, NULL), ?, idle_secs FROM tickets WHERE id = ? RETURNING id
        """.trimIndent(),
        device.id, now, now, now, ticket.id,
    ) { it.getLong("id") }.single()
    db.execute("UPDATE tickets SET status = 'granted', lease_id = ? WHERE id = ?", lease, ticket.id)
    db.record(Event(now, "granted", device.id, lease, ticket.id, ticket.owner, ticket.purpose))
}

internal fun enqueue(db: Connection, request: ClaimRequest, now: Long, ask: Ask?, held: List<ListedDevice>): ClaimResult.Queued {
    val secret = HolderKey.newSecret()
    val id = db.query(
        """
        INSERT INTO tickets(owner, owner_kind, purpose, want, idle_secs, created_at, token_hash, status)
        VALUES (?, 'agent', ?, ?, ?, ?, ?, 'waiting') RETURNING id
        """.trimIndent(),
        request.owner, request.purpose, Json.encodeToString(request.want), request.idleSecs, now, HolderKey.hash(secret),
    ) { it.getLong("id") }.single()
    db.record(Event(now, "queued", ticketId = id, owner = request.owner, detail = request.purpose))
    val asked = ask?.let { ask(db, it, waitingTickets(db).first { ticket -> ticket.id == id }, held, now) }
    return ClaimResult.Queued(HolderKey(id, secret), position(db, id), asked?.notAsked, asked?.late ?: false)
}

/** Collects the lease of a ticket whose turn has come, bound to [boundPid]. Otherwise notes that the process [pid] waits for it. */
fun Ledger.checkIn(ticket: HolderKey, pid: Long, now: Long, boundPid: Long? = null): Turn = asTicketHolder(ticket, now) { db, offer ->
    if (offer != null) return@asTicketHolder Turn.Granted(collect(db, offer, ticket.id, now, boundPid))
    val fresh = db.query("SELECT waiter_seen FROM tickets WHERE id = ?", ticket.id) { it.longOrNull("waiter_seen") }.single() == null
    db.execute(
        """
        UPDATE tickets SET waiter_pid = ?, waiter_seen = ?
        WHERE id = ? AND (waiter_pid IS NOT ? OR waiter_seen IS NULL OR waiter_seen NOT BETWEEN ? AND ?)
        """.trimIndent(),
        pid, now, ticket.id, pid, now - SEEN_EVERY_SECS, now,
    )
    waiting(db, ticket.id, now, fresh)
}

/** Notes that nobody waits for the ticket any more. Its turn can still have come at the last moment. */
fun Ledger.stopWaiting(ticket: HolderKey, now: Long, boundPid: Long? = null): Turn = asTicketHolder(ticket, now) { db, offer ->
    if (offer != null) return@asTicketHolder Turn.Granted(collect(db, offer, ticket.id, now, boundPid))
    db.execute("UPDATE tickets SET waiter_pid = NULL, waiter_seen = ? WHERE id = ?", now, ticket.id)
    waiting(db, ticket.id, now, fresh = false)
}

private fun waiting(db: Connection, id: Long, now: Long, fresh: Boolean): Turn.Waiting {
    val running = db.query("SELECT id FROM tickets WHERE status = 'waiting' AND waiter_pid IS NOT NULL AND waiter_seen > ?", now - LOST_AFTER_SECS) { it.getLong("id") }
    val ahead = waitingTickets(db).map { it.id }.takeWhile { it != id }
    return Turn.Waiting(position(db, id), first = ahead.none { it in running }, activeLeases(db).map { it.id }.toSet(), requestOf(db, id), fresh)
}

/** Leaves the queue. A lease that was granted but not collected ends too. */
fun Ledger.cancel(ticket: HolderKey, now: Long): Ticket = asTicketHolder(ticket, now) { db, offer ->
    if (offer != null) end(db, offer, "released", now)
    db.query("SELECT * FROM tickets WHERE id = ?", ticket.id, map = ::ticket).single().also { cancel(db, it, "by its owner", now) }
}

internal fun cancel(db: Connection, ticket: Ticket, reason: String, now: Long) {
    db.execute("UPDATE tickets SET status = 'cancelled' WHERE id = ?", ticket.id)
    db.record(Event(now, "ticket_cancelled", ticketId = ticket.id, owner = ticket.owner, detail = reason))
}

private const val SEEN_EVERY_SECS = 5L
private const val LOST_AFTER_SECS = 30L

private fun collect(db: Connection, offer: Lease, ticketId: Long, now: Long, boundPid: Long?): ClaimResult.Granted {
    val secret = HolderKey.newSecret()
    db.execute(
        "UPDATE leases SET token_hash = ?, confirmed_at = ?, last_activity = ?, bound_pid = ? WHERE id = ?",
        HolderKey.hash(secret), now, now, boundPid, offer.id,
    )
    db.record(Event(now, "collected", offer.deviceId, offer.id, ticketId, offer.owner))
    return ClaimResult.Granted(HolderKey(offer.id, secret), devices(db).first { it.id == offer.deviceId }, checkNotNull(offer.idleSecs))
}

/** Runs [block] with the lease that waits to be collected, or with null while the ticket is in the queue. */
private fun <T> Ledger.asTicketHolder(key: HolderKey, now: Long, block: (Connection, Lease?) -> T): T {
    reap(now)
    return write { db ->
        val (hash, status, leaseId) = db.query("SELECT token_hash, status, lease_id FROM tickets WHERE id = ?", key.id) {
            Triple(it.getString("token_hash"), it.getString("status"), it.longOrNull("lease_id"))
        }.firstOrNull() ?: throw UnknownTicketException("There is no ticket ${key.id}.")
        key.check("ticket", hash)
        when (status) {
            "waiting" -> block(db, null)
            "cancelled" -> throw UnknownTicketException("Ticket ${key.id} was cancelled: ${cancelReason(db, key.id)}.")
            else -> block(db, offer(db, key.id, checkNotNull(leaseId)))
        }
    }
}

private fun offer(db: Connection, ticketId: Long, leaseId: Long): Lease {
    activeLeases(db).firstOrNull { it.id == leaseId && !it.confirmed }?.let { return it }
    val (collected, reason, message) = db.query("SELECT confirmed_at, end_reason, end_message FROM leases WHERE id = ?", leaseId) {
        Triple(it.longOrNull("confirmed_at") != null, it.getString("end_reason"), it.getString("end_message"))
    }.single()
    throw UnknownTicketException(
        when {
            collected -> "Ticket $ticketId was already used for lease $leaseId."
            reason == "unclaimed" -> "Ticket $ticketId got lease $leaseId, but nobody collected it within ${GRACE_SECS}s."
            else -> "Ticket $ticketId got lease $leaseId, but that ended before anyone collected it: ${ending(reason, message)}."
        },
    )
}

private fun cancelReason(db: Connection, id: Long) =
    db.query("SELECT detail FROM events WHERE ticket_id = ? AND type = 'ticket_cancelled' ORDER BY id DESC LIMIT 1", id) { it.getString("detail") }
        .firstOrNull() ?: "unknown reason"
