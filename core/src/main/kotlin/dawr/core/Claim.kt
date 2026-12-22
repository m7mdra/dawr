package dawr.core

import java.sql.Connection

enum class WantedKind(val id: String, internal val kinds: Set<DeviceKind>) {
    EMULATOR("emulator", setOf(DeviceKind.ANDROID_EMU)),
    REAL("real", setOf(DeviceKind.ANDROID_REAL, DeviceKind.IOS_REAL)),
    SIM("sim", setOf(DeviceKind.IOS_SIM)),
}

/** The filters of a claim. A null one accepts every device. */
data class Want(
    val platform: String? = null,
    val kind: WantedKind? = null,
    val device: String? = null,
    val minOs: Int? = null,
)

data class ClaimRequest(val want: Want, val owner: String, val purpose: String?, val idleSecs: Long)

sealed interface ClaimResult {
    /** [key] exists only here. The ledger keeps a hash of its secret. */
    class Granted(val key: LeaseKey, val device: Device, val idleSecs: Long) : ClaimResult

    class Busy(val held: List<ListedDevice>) : ClaimResult

    /** [unusable] fit the filters but are not online, or did not answer the last look. */
    class NoMatch(val unusable: List<Device>) : ClaimResult
}

/** Takes the first free device that fits. [lookedAt] is when the last look for devices started. */
fun Ledger.claim(request: ClaimRequest, lookedAt: Long, now: Long): ClaimResult {
    endIdleLeases(now)
    return write { db ->
        val leases = activeLeases(db).associateBy { it.deviceId }
        val fitting = fitting(candidates(db), request.want)
        val free = fitting.filter { it.device.id !in leases && it.usable(lookedAt) }
        val chosen = free.firstOrNull { it.device.state == DeviceState.ONLINE } ?: free.firstOrNull()
        val held = fitting.mapNotNull { candidate -> leases[candidate.device.id]?.let { ListedDevice(candidate.device, it) } }
        when {
            chosen != null -> grant(db, chosen.device, request, now)
            held.isNotEmpty() -> ClaimResult.Busy(held)
            else -> ClaimResult.NoMatch(fitting.map { it.device })
        }
    }
}

private class Candidate(val device: Device, val osNum: Int?, val lastSeen: Long) {
    fun usable(lookedAt: Long) = when (device.state) {
        DeviceState.ONLINE, DeviceState.SHUTDOWN -> device.kind.addedByHand || lastSeen >= lookedAt
        else -> false
    }
}

private fun candidates(db: Connection): List<Candidate> {
    val details = db.query("SELECT id, os_num, last_seen FROM devices") { row ->
        row.getString("id") to (row.getInt("os_num").takeUnless { row.wasNull() } to row.getLong("last_seen"))
    }.toMap()
    return devices(db).map { device -> details.getValue(device.id).let { (osNum, lastSeen) -> Candidate(device, osNum, lastSeen) } }
}

private fun fitting(candidates: List<Candidate>, want: Want): List<Candidate> {
    val fitting = candidates.filter {
        (want.platform == null || it.device.kind.platform == want.platform) &&
            (want.kind == null || it.device.kind in want.kind.kinds) &&
            (want.minOs == null || it.osNum != null && it.osNum >= want.minOs)
    }
    val text = want.device ?: return fitting
    val exact = fitting.filter { with(it.device) { listOf(id, name, nativeId) }.any { full -> full.equals(text, ignoreCase = true) } }
    return exact.ifEmpty { fitting.filter { with(it.device) { listOf(id, name) }.any { full -> full.contains(text, ignoreCase = true) } } }
}

private fun grant(db: Connection, device: Device, request: ClaimRequest, now: Long): ClaimResult.Granted {
    val secret = LeaseKey.newSecret()
    val id = db.query(
        """
        INSERT INTO leases(device_id, owner, owner_kind, purpose, granted_at, token_hash, confirmed_at, last_activity, idle_secs)
        VALUES (?, ?, 'agent', ?, ?, ?, ?, ?, ?) RETURNING id
        """.trimIndent(),
        device.id, request.owner, request.purpose, now, LeaseKey.hash(secret), now, now, request.idleSecs,
    ) { it.getLong("id") }.single()
    db.record(Event(now, "granted", device.id, id, owner = request.owner, detail = request.purpose))
    return ClaimResult.Granted(LeaseKey(id, secret), device, request.idleSecs)
}
