package dawr.core

import java.security.MessageDigest
import java.sql.Connection

class UnknownLeaseException(message: String) : Exception(message)

class NotHolderException(message: String) : Exception(message)

/** Resets the idle timer. */
fun Ledger.renew(key: LeaseKey, now: Long): Lease = asHolder(key, now) { db, lease ->
    db.execute("UPDATE leases SET last_activity = ? WHERE id = ?", now, lease.id)
    lease.copy(lastActivity = now)
}

fun Ledger.release(key: LeaseKey, now: Long): Lease = asHolder(key, now) { db, lease ->
    end(db, lease, "released", now)
    lease
}

/** Ends every lease that had no activity for its idle timeout. */
fun Ledger.endIdleLeases(now: Long) {
    if (read { idleLeases(it, now) }.isEmpty()) return
    write { db -> idleLeases(db, now).forEach { end(db, it, "idle_expired", now) } }
}

private fun idleLeases(db: Connection, now: Long) =
    activeLeases(db).filter { it.idleSecs != null && now - it.lastActivity >= it.idleSecs }

private fun end(db: Connection, lease: Lease, reason: String, now: Long) {
    db.execute("UPDATE leases SET ended_at = ?, end_reason = ? WHERE id = ?", now, reason, lease.id)
    db.record(Event(now, reason, lease.deviceId, lease.id, owner = lease.owner))
}

/** Runs [block] on the active lease that [key] opens. */
private fun <T> Ledger.asHolder(key: LeaseKey, now: Long, block: (Connection, Lease) -> T): T {
    endIdleLeases(now)
    return write { db ->
        val (hash, endReason) = db.query("SELECT token_hash, end_reason FROM leases WHERE id = ?", key.id) {
            it.getString("token_hash") to it.getString("end_reason")
        }.firstOrNull() ?: throw UnknownLeaseException("There is no lease ${key.id}.")
        checkSecret(key, hash)
        val lease = activeLeases(db).firstOrNull { it.id == key.id } ?: throw UnknownLeaseException("Lease ${key.id} has ended: $endReason.")
        block(db, lease)
    }
}

private fun checkSecret(key: LeaseKey, hash: String?) {
    val secret = key.secret ?: throw NotHolderException("Not the holder of lease ${key.id}: the suffix is missing.")
    if (hash == null || !MessageDigest.isEqual(LeaseKey.hash(secret).encodeToByteArray(), hash.encodeToByteArray())) {
        throw NotHolderException("Not the holder of lease ${key.id}: the suffix is wrong.")
    }
}
