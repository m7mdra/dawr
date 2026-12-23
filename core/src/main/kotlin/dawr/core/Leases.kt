package dawr.core

import java.sql.Connection

/** [takenOver] is set for the holder of a lease that a person took over. [released] is true when the holder ended it. */
class UnknownLeaseException(message: String, val takenOver: TakenOver? = null, val released: Boolean = false) : Exception(message)

/** Resets the idle timer. */
fun Ledger.renew(key: HolderKey, now: Long): Lease = asHolder(key, now) { db, lease ->
    db.execute("UPDATE leases SET last_activity = ? WHERE id = ?", now, lease.id)
    db.record(Event(now, "renewed", lease.deviceId, lease.id, owner = lease.owner))
    lease.copy(lastActivity = now)
}

/** The result is still ending when a command runs. */
fun Ledger.release(key: HolderKey, now: Long): Lease = release(key, "released", now, mayBeEnding = false)

/** Like [release], but a running command is stopped. This also hurries a release that waits for it. */
fun Ledger.releaseNow(key: HolderKey, now: Long): Lease = release(key, "released_now", now, mayBeEnding = true)

private fun Ledger.release(key: HolderKey, reason: String, now: Long, mayBeEnding: Boolean): Lease {
    val lease = asHolder(key, now, mayBeEnding) { db, lease ->
        // When a person stops the command, their reason stays, because the agent has to read it.
        lease.also {
            if (it.ending && !mayFinish(db, it.id)) return@also
            sayYes(db, it.id)
            end(db, it, reason, now)
        }
    }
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
internal fun <T> Ledger.asHolder(key: HolderKey, now: Long, mayBeEnding: Boolean = false, block: (Connection, Lease) -> T): T {
    reap(now)
    return write { db ->
        val (hash, reason) = db.query("SELECT token_hash, end_reason, end_message FROM leases WHERE id = ?", key.id) {
            it.getString("token_hash") to it.getString("end_reason")?.let { reason -> ending(reason, it.getString("end_message")) }
        }.firstOrNull() ?: throw UnknownLeaseException("There is no lease ${key.id}.")
        key.check("lease", hash)
        // The release of a person comes with a message.
        val released = reason == "released" || reason == "released_now"
        val lease = activeLeases(db).firstOrNull { it.id == key.id } ?: throw UnknownLeaseException("Lease ${key.id} has ended: $reason.", takenOver(db, key.id), released)
        if (lease.ending && !mayBeEnding) throw UnknownLeaseException("Lease ${key.id} is ending: $reason.", released = released)
        block(db, lease)
    }
}
