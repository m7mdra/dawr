package dawr.core

import java.sql.Connection

/** What the app shows, from one snapshot. */
data class Board(val cards: List<Card>, val queue: List<Ticket>, val events: List<Event>)

/** A device with the last command on its lease. [runningSince] is the start of the oldest command that still runs. */
data class Card(val device: Device, val lease: Lease?, val lastCommand: String?, val runningSince: Long?, val request: Request? = null)

fun Ledger.board(eventLimit: Int = 200): Board = read { db ->
    val leases = activeLeases(db).associateBy { it.deviceId }
    val running = db.query("SELECT lease_id, min(started_at) AS since FROM execs WHERE ended_at IS NULL GROUP BY lease_id") {
        it.getLong("lease_id") to it.getLong("since")
    }.toMap()
    val requests = openRequests(db).associateBy { it.leaseId }
    val cards = devices(db).map { device ->
        val lease = leases[device.id]
        Card(device, lease, lease?.let { lastCommand(db, it) }, lease?.let { running[it.id] }, lease?.let { requests[it.id] })
    }
    Board(cards, waitingTickets(db), lastEvents(db, eventLimit))
}

/** Asks `execs` first, because a lease without a command would make the second query read every event. */
private fun lastCommand(db: Connection, lease: Lease): String? {
    db.query("SELECT 1 FROM execs WHERE lease_id = ? LIMIT 1", lease.id) { true }.ifEmpty { return null }
    return db.query("SELECT detail FROM events WHERE lease_id = ? AND type = 'exec' ORDER BY id DESC LIMIT 1", lease.id) { it.getString("detail") }.firstOrNull()
}
