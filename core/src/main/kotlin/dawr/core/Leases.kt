package dawr.core

import java.sql.Connection

class UnknownLeaseException(message: String) : Exception(message)

/** Resets the idle timer. */
fun Ledger.renew(key: HolderKey, now: Long): Lease = asHolder(key, now) { db, lease ->
    db.execute("UPDATE leases SET last_activity = ? WHERE id = ?", now, lease.id)
    lease.copy(lastActivity = now)
}

fun Ledger.release(key: HolderKey, now: Long): Lease = asHolder(key, now) { db, lease ->
    end(db, lease, "released", now)
    lease
}

internal fun end(db: Connection, lease: Lease, reason: String, now: Long) {
    db.execute("UPDATE leases SET ended_at = ?, end_reason = ? WHERE id = ?", now, reason, lease.id)
    db.record(Event(now, reason, lease.deviceId, lease.id, owner = lease.owner))
}

/** Runs [block] on the active lease that [key] opens. */
private fun <T> Ledger.asHolder(key: HolderKey, now: Long, block: (Connection, Lease) -> T): T {
    reap(now)
    return write { db ->
        val (hash, endReason) = db.query("SELECT token_hash, end_reason FROM leases WHERE id = ?", key.id) {
            it.getString("token_hash") to it.getString("end_reason")
        }.firstOrNull() ?: throw UnknownLeaseException("There is no lease ${key.id}.")
        key.check("lease", hash)
        val lease = activeLeases(db).firstOrNull { it.id == key.id } ?: throw UnknownLeaseException("Lease ${key.id} has ended: $endReason.")
        block(db, lease)
    }
}
