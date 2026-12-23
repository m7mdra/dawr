package dawr.core

import java.sql.Connection
import java.sql.ResultSet

/** Devices, active leases, waiting tickets, open requests and the last [eventLimit] events. */
fun Ledger.status(eventLimit: Int = 10): Status = read { db ->
    Status(devices(db), activeLeases(db), waitingTickets(db), lastEvents(db, eventLimit), openRequests(db))
}

/** Call it in the same transaction as the change it describes. */
internal fun Connection.record(event: Event) = execute(
    "INSERT INTO events(ts, type, device_id, lease_id, ticket_id, owner, detail) VALUES (?, ?, ?, ?, ?, ?, ?)",
    event.ts, event.type, event.deviceId, event.leaseId, event.ticketId, event.owner, event.detail,
)

/** Like [record], but only once when agents repeat what did not work. */
internal fun Connection.recordOnce(event: Event) {
    if (lastEvents(this, 1).firstOrNull()?.copy(ts = event.ts) != event) record(event)
}

internal fun devices(db: Connection) =
    db.query("SELECT id, kind, native_id, name, os, state FROM devices ORDER BY id") {
        Device(
            id = it.getString("id"),
            kind = DeviceKind.of(it.getString("kind")),
            nativeId = it.getString("native_id"),
            name = it.getString("name"),
            os = it.getString("os"),
            state = DeviceState.of(it.getString("state")),
        )
    }

internal fun activeLeases(db: Connection) =
    db.query("SELECT *, EXISTS (SELECT 1 FROM execs WHERE lease_id = leases.id AND ended_at IS NULL) AS running FROM leases WHERE ended_at IS NULL ORDER BY id") {
        Lease(
            id = it.getLong("id"),
            deviceId = it.getString("device_id"),
            owner = it.getString("owner"),
            ownerKind = it.getString("owner_kind"),
            purpose = it.getString("purpose"),
            grantedAt = it.getLong("granted_at"),
            lastActivity = it.getLong("last_activity"),
            idleSecs = it.longOrNull("idle_secs"),
            ending = it.longOrNull("ending_at") != null,
            confirmed = it.longOrNull("confirmed_at") != null,
            running = it.getBoolean("running"),
            boundPid = it.longOrNull("bound_pid"),
            expiresAt = it.longOrNull("expires_at"),
        )
    }

/** The queue in the order in which it is served. */
internal fun waitingTickets(db: Connection) =
    db.query("SELECT * FROM tickets WHERE status = 'waiting' ORDER BY priority DESC, id", map = ::ticket)

internal fun ticket(row: ResultSet) = Ticket(
    id = row.getLong("id"),
    owner = row.getString("owner"),
    ownerKind = row.getString("owner_kind"),
    purpose = row.getString("purpose"),
    want = row.getString("want"),
    priority = row.getInt("priority"),
    createdAt = row.getLong("created_at"),
)

internal fun lastEvents(db: Connection, limit: Int) =
    db.query("SELECT * FROM events ORDER BY id DESC LIMIT ?", limit) {
        Event(
            ts = it.getLong("ts"),
            type = it.getString("type"),
            deviceId = it.getString("device_id"),
            leaseId = it.longOrNull("lease_id"),
            ticketId = it.longOrNull("ticket_id"),
            owner = it.getString("owner"),
            detail = it.getString("detail"),
        )
    }

internal fun ResultSet.longOrNull(column: String): Long? = getLong(column).takeUnless { wasNull() }
