package dawr.core

import java.nio.file.Files
import java.sql.Connection
import java.sql.ResultSet

/**
 * Someone in the queue asks the holder of a lease for its device. Only the holder decides, and without an answer nothing
 * changes. [seen] is true when it has reached the holder, and [declined] is the message of a holder that said no. To say
 * yes, the holder releases the lease.
 */
data class Request(
    val leaseId: Long,
    val ticketId: Long,
    val owner: String,
    val reason: String,
    val askedAt: Long,
    val seen: Boolean = false,
    val declined: String? = null,
)

/** An agent as a Claude Code hook sees it. [agent] is null for the main one of a [session]. */
data class AgentRef(val session: String, val agent: String?)

/** The longest reason and the longest message. */
const val MAX_REQUEST_TEXT = 500

/** Part of a claim. [lost] is a lease that a person took over: its agent goes in front as long as the person has the device. */
class Ask(val reason: String, val lost: HolderKey? = null)

class AmbiguousAskException(message: String) : Exception(message)

class NoRequestException(message: String) : Exception(message)

class NotTakenOverException(message: String) : Exception(message)

/** Why the holder was not asked. [declined] is the message of a holder who has already said no to somebody. */
class NotAsked(val reason: String, val declined: String? = null)

/** What came of an [Ask]. [notAsked] is null when the holder is asked. [late] is true when the lost lease gave no priority any more. */
internal class Asked(val notAsked: NotAsked?, val late: Boolean)

/** Asks the holder of the one device that the ticket waits for. */
internal fun ask(db: Connection, ask: Ask, ticket: Ticket, held: List<ListedDevice>, now: Long): Asked {
    val (device, holder) = held.singleOrNull()
        ?: throw AmbiguousAskException("A request goes to one holder, and these devices fit: ${held.joinToString(", ") { it.device.id }}.")
    val lease = checkNotNull(holder)
    val late = ask.lost != null && !putInFrontOfAgents(db, ticket, ask.lost, device)
    return Asked(ask(db, ask.reason, ticket, device, lease, now), late)
}

private fun ask(db: Connection, reason: String, ticket: Ticket, device: Device, lease: Lease, now: Long): NotAsked? {
    val earlier = requests(db, "r.lease_id = ? AND (r.declined_at IS NOT NULL OR t.status = 'waiting')", lease.id).firstOrNull()
    if (lease.ending) return NotAsked("the lease of ${lease.owner} is already ending")
    if (earlier?.declined != null) return NotAsked("the holder has already declined: ${earlier.declined}", earlier.declined)
    if (earlier != null) {
        val why = "${earlier.owner} has already asked for this device"
        db.record(Event(now, NOT_ASKED, device.id, lease.id, ticket.id, ticket.owner, why))
        return NotAsked(why)
    }
    db.execute("INSERT INTO requests(lease_id, ticket_id, reason, asked_at) VALUES (?, ?, ?, ?)", lease.id, ticket.id, reason, now)
    db.record(Event(now, "asked", device.id, lease.id, ticket.id, ticket.owner, reason))
    return null
}

/** A person took the device of the lease [leaseId], and has it or is about to get it. */
data class TakenOver(val leaseId: Long, val deviceId: String)

/** Null unless the [key] is the one of such a lease. */
fun Ledger.takenOver(key: HolderKey): TakenOver? = read { db ->
    val hash = db.query("SELECT token_hash FROM leases WHERE id = ?", key.id) { it.getString("token_hash") }.firstOrNull()
    if (key.opens(hash)) takenOver(db, key.id) else null
}

internal fun takenOver(db: Connection, leaseId: Long): TakenOver? {
    val deviceId = db.query("SELECT device_id FROM leases WHERE id = ? AND end_reason = 'taken_over'", leaseId) { it.getString("device_id") }.firstOrNull() ?: return null
    val next = db.query("SELECT min(id) AS next FROM leases WHERE device_id = ? AND id > ?", deviceId, leaseId) { it.longOrNull("next") }.single()
    // The person gets the lease when the device has answered, which can take some seconds.
    val stillTaken = if (next == null) ticketOfPerson(db, deviceId) != null else activeLeases(db).any { it.id == next }
    return if (stillTaken) TakenOver(leaseId, deviceId) else null
}

/** Returns false and changes nothing when the person has given the device back since. */
private fun putInFrontOfAgents(db: Connection, ticket: Ticket, lost: HolderKey, device: Device): Boolean {
    val (hash, fits) = db.query("SELECT token_hash, device_id = ? AND end_reason = 'taken_over' AS fits FROM leases WHERE id = ?", device.id, lost.id) {
        it.getString("token_hash") to it.getBoolean("fits")
    }.firstOrNull() ?: throw UnknownLeaseException("There is no lease ${lost.id}.")
    lost.check("lease", hash)
    if (!fits) throw NotTakenOverException("Lease ${lost.id} is not one that a person took over on ${device.id}.")
    if (takenOver(db, lost.id) == null) return false
    putInFrontOfAgents(db, ticket.id)
    return true
}

/** People stay in front, and so does every agent that a person moved there. */
private fun putInFrontOfAgents(db: Connection, ticketId: Long) {
    if (db.query("SELECT id FROM tickets WHERE id = ? AND $PLACED_BY_PERSON", ticketId) { it.getLong("id") }.isNotEmpty()) return
    val front = db.query("SELECT coalesce(max(priority), 0) + 1 AS front FROM tickets WHERE status = 'waiting' AND NOT $PLACED_BY_PERSON") { it.getInt("front") }.single()
    db.execute("UPDATE tickets SET priority = ? WHERE id = ?", front, ticketId)
    db.execute("UPDATE tickets SET priority = priority + ? WHERE status = 'waiting' AND $PLACED_BY_PERSON", front + 1)
}

private const val PLACED_BY_PERSON =
    "(owner_kind = 'human' OR EXISTS (SELECT 1 FROM events WHERE events.ticket_id = tickets.id AND events.type = '$MOVED_TO_FRONT'))"

/** The open request to the holder of a lease. */
fun Ledger.request(key: HolderKey, now: Long): Request? = asHolder(key, now) { db, lease -> openRequest(db, lease.id) }

/** The holder gives its device back. That is a yes to a request that it has seen, so [putInFrontOfAgents] moves the one who asked. */
internal fun sayYes(db: Connection, leaseId: Long) {
    openRequest(db, leaseId)?.takeIf { it.seen }?.let { putInFrontOfAgents(db, it.ticketId) }
}

/** The holder says no. Whoever asked reads the [message] and stays in the queue. */
fun Ledger.decline(key: HolderKey, message: String, now: Long): Request = asHolder(key, now) { db, lease -> decline(db, lease, message, now) }

internal fun decline(db: Connection, lease: Lease, message: String, now: Long): Request {
    val request = openRequest(db, lease.id) ?: throw NoRequestException("Nobody asks for lease ${lease.id}.")
    db.execute("UPDATE requests SET declined_at = ?, message = ?, told_at = coalesce(told_at, ?) WHERE lease_id = ? AND ticket_id = ?", now, message, now, lease.id, request.ticketId)
    db.record(Event(now, "declined", lease.deviceId, lease.id, request.ticketId, lease.owner, message))
    return request.copy(seen = true, declined = message)
}

/** The open request of a lease, unless the holder has seen it. */
fun Ledger.takeRequest(leaseId: Long, now: Long): Request? = takeRequests("r.lease_id = ?", leaseId, now = now).firstOrNull()

/** The same for every device that a person holds. */
fun Ledger.takeRequestsToPeople(now: Long): List<Request> = takeRequests("l.owner_kind = 'human'", now = now)

/**
 * The same for the leases that an [agent] holds. Several agents share a session, so only a key shows who the holder is:
 * [used] are the keys in the command that the agent runs now.
 */
fun Ledger.takeRequests(agent: AgentRef, used: List<HolderKey>, now: Long): List<Request> {
    noteHolder(agent, used)
    val taken = takeRequests("l.session_id = ? AND l.agent_id IS ?", agent.session, agent.agent, now = now)
    if (home.hasNews() && !read(::agentsHaveNews)) write(::updateNews)
    return taken
}

/** Part of a transaction that writes, so no two processes do it at once. */
internal fun Ledger.updateNews(db: Connection) {
    if (agentsHaveNews(db)) Files.write(home.newsFile, ByteArray(0)) else Files.deleteIfExists(home.newsFile)
}

private fun agentsHaveNews(db: Connection) = requests(db, "$OPEN AND r.told_at IS NULL AND l.owner_kind = 'agent'").isNotEmpty()

/** The guard refused a command. The last lease that the [agent] used, if there is one, tells its name. */
fun Ledger.recordBlocked(agent: AgentRef?, reason: String, now: Long) = write { db ->
    val owner = agent?.let {
        db.query("SELECT owner FROM leases WHERE session_id = ? AND agent_id IS ? ORDER BY id DESC LIMIT 1", it.session, it.agent) { row -> row.getString("owner") }.firstOrNull()
    }
    db.recordOnce(Event(now, "blocked", owner = owner, detail = forLog(reason)))
}

private fun Ledger.noteHolder(agent: AgentRef, used: List<HolderKey>) {
    if (used.isEmpty()) return
    val known = "SELECT token_hash FROM leases WHERE id = ? AND ended_at IS NULL AND (session_id IS NOT ? OR agent_id IS NOT ?)"
    used.forEach { key ->
        val hash = read { db -> db.query(known, key.id, agent.session, agent.agent) { it.getString("token_hash") } }.firstOrNull() ?: return@forEach
        if (key.opens(hash)) write { it.execute("UPDATE leases SET session_id = ?, agent_id = ? WHERE id = ?", agent.session, agent.agent, key.id) }
    }
}

private fun Ledger.takeRequests(which: String, vararg args: Any?, now: Long): List<Request> {
    val untold = "$which AND $OPEN AND r.told_at IS NULL"
    if (read { requests(it, untold, *args) }.isEmpty()) return emptyList()
    return write { db ->
        requests(db, untold, *args).onEach { request ->
            db.execute("UPDATE requests SET told_at = ? WHERE lease_id = ? AND ticket_id = ?", now, request.leaseId, request.ticketId)
            val holder = activeLeases(db).first { it.id == request.leaseId }
            db.record(Event(now, "request_seen", holder.deviceId, holder.id, request.ticketId, holder.owner))
        }
    }
}

internal fun openRequests(db: Connection) = requests(db, OPEN)

private fun openRequest(db: Connection, leaseId: Long) = requests(db, "r.lease_id = ? AND $OPEN", leaseId).firstOrNull()

/**
 * What a ticket has asked, while the asked holder has the device. For a ticket that could not ask because of another
 * request, it is that request as soon as the holder has declined it.
 */
internal fun requestOf(db: Connection, ticketId: Long): Request? =
    requests(db, "r.ticket_id = ? AND l.ended_at IS NULL", ticketId).firstOrNull()
        ?: requests(db, "r.declined_at IS NOT NULL AND l.ended_at IS NULL AND $WANTED_TO_ASK", ticketId).firstOrNull()

/** The event of a ticket that could not ask, because the holder already had a request. */
private const val NOT_ASKED = "not_asked"

private const val WANTED_TO_ASK = "EXISTS (SELECT 1 FROM events e WHERE e.lease_id = r.lease_id AND e.ticket_id = ? AND e.type = '$NOT_ASKED')"

private const val OPEN = "r.declined_at IS NULL AND t.status = 'waiting' AND l.ended_at IS NULL"

private fun requests(db: Connection, where: String, vararg args: Any?): List<Request> =
    db.query("SELECT r.*, t.owner FROM requests r JOIN tickets t ON t.id = r.ticket_id JOIN leases l ON l.id = r.lease_id WHERE $where ORDER BY r.id", *args, map = ::request)

private fun request(row: ResultSet) = Request(
    leaseId = row.getLong("lease_id"),
    ticketId = row.getLong("ticket_id"),
    owner = row.getString("owner"),
    reason = row.getString("reason"),
    askedAt = row.getLong("asked_at"),
    seen = row.longOrNull("told_at") != null,
    declined = row.getString("message"),
)
