package dawr.core

import java.sql.Connection

class UnknownLeaseException(message: String) : Exception(message)

/** Resets the idle timer. */
fun Ledger.renew(key: HolderKey, now: Long): Lease = asHolder(key, now) { db, lease ->
    db.execute("UPDATE leases SET last_activity = ? WHERE id = ?", now, lease.id)
    lease.copy(lastActivity = now)
}

/** The result is still ending when a command runs. */
fun Ledger.release(key: HolderKey, now: Long): Lease {
    val lease = asHolder(key, now) { db, lease -> lease.also { end(db, it, "released", now) } }
    finish(lease.id, now)
    return lease.copy(ending = read(::activeLeases).any { it.id == lease.id })
}

/**
 * The lease becomes an ending one. It keeps its device while a command runs, and until [finish] has cleared the device of
 * what earlier commands left there.
 */
internal fun end(db: Connection, lease: Lease, reason: String, now: Long, message: String? = null) {
    db.execute("UPDATE leases SET ending_at = ?, end_reason = ?, end_message = ? WHERE id = ?", now, reason, message, lease.id)
    if (lease.running) {
        db.record(Event(now, "ending", lease.deviceId, lease.id, owner = lease.owner, detail = ending(reason, message)))
    } else if (!hasRunCommands(db, lease.id)) {
        finishEnding(db, lease.id, now)
    }
}

/** Ends an ending lease when its last command is gone. */
internal fun finishEnding(db: Connection, leaseId: Long, now: Long) {
    val lease = activeLeases(db).firstOrNull { it.id == leaseId && it.ending && !it.running } ?: return
    val (reason, message) = db.query("UPDATE leases SET ended_at = ? WHERE id = ? RETURNING end_reason, end_message", now, leaseId) {
        it.getString("end_reason") to it.getString("end_message")
    }.single()
    db.record(Event(now, reason, lease.deviceId, leaseId, owner = lease.owner, detail = message))
}

internal fun ending(reason: String, message: String?) = listOfNotNull(reason, message).joinToString(", ")

/** Runs [block] on the active lease that [key] opens. An ending lease is not active for its holder. */
internal fun <T> Ledger.asHolder(key: HolderKey, now: Long, block: (Connection, Lease) -> T): T {
    reap(now)
    return write { db ->
        val (hash, reason) = db.query("SELECT token_hash, end_reason, end_message FROM leases WHERE id = ?", key.id) {
            it.getString("token_hash") to it.getString("end_reason")?.let { reason -> ending(reason, it.getString("end_message")) }
        }.firstOrNull() ?: throw UnknownLeaseException("There is no lease ${key.id}.")
        key.check("lease", hash)
        val lease = activeLeases(db).firstOrNull { it.id == key.id } ?: throw UnknownLeaseException("Lease ${key.id} has ended: $reason.")
        if (lease.ending) throw UnknownLeaseException("Lease ${key.id} is ending: $reason.")
        block(db, lease)
    }
}
