package dawr.core

import java.sql.Connection
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class NativeIdTakenException(nativeId: String, deviceId: String) :
    Exception("$nativeId is already registered as $deviceId.")

/** Every device with its active lease. */
fun Ledger.listDevices(): List<ListedDevice> = read { db ->
    val leases = activeLeases(db).associateBy { it.deviceId }
    devices(db).map { ListedDevice(it, leases[it.id]) }
}

/** Registers a device by hand. The same name again updates it. */
fun Ledger.addDevice(nativeId: String, kind: DeviceKind, name: String, now: Long): Device {
    require(kind.addedByHand) { "Dawr finds ${kind.id} devices by itself." }
    return write { db -> add(db, nativeId, kind, name, now) }
}

private fun add(db: Connection, nativeId: String, kind: DeviceKind, name: String, now: Long): Device {
    val id = "manual:$name"
    db.query("SELECT id FROM devices WHERE native_id = ? COLLATE NOCASE AND id <> ?", nativeId, id) { it.getString("id") }
        .firstOrNull()?.let { throw NativeIdTakenException(nativeId, it) }
    db.execute(
        """
        INSERT INTO devices(id, kind, native_id, name, state, manual, last_seen) VALUES (?, ?, ?, ?, ?, 1, ?)
        ON CONFLICT(id) DO UPDATE SET kind = excluded.kind, native_id = excluded.native_id, last_seen = excluded.last_seen
        """.trimIndent(),
        id, kind.id, nativeId, name, DeviceState.ONLINE.id, now,
    )
    db.record(Event(now, "device_added", id))
    return devices(db).first { it.id == id }
}

/** Asks every source at once and stores what they found. */
internal fun Ledger.look(providers: List<DeviceProvider>, startedAt: Instant): Refresh {
    // The tools can take seconds, so they run before the transaction.
    val answers = askAll(providers)
    val answered = write { db ->
        answers.flatMap { answer -> answer.discovery?.let { store(db, answer.provider.kinds, it, startedAt.epochSecond) }.orEmpty() }
    }
    val warnings = answers.flatMap { answer -> answer.warnings.map { "${answer.provider.name}: ${it.replace(Regex("\\s+"), " ")}" } }
    return Refresh(startedAt, answered.toSet(), warnings, answers.filterNot { it.available }.map { it.provider.name }.toSet())
}

/** Without a [discovery] the source is missing or failed, so its devices keep their last state. */
private class Answer(val provider: DeviceProvider, val available: Boolean, val discovery: Discovery?, val warnings: List<String>)

private fun askAll(providers: List<DeviceProvider>): List<Answer> {
    if (providers.isEmpty()) return emptyList()
    return Executors.newFixedThreadPool(providers.size).use { pool ->
        val answers = providers.map { pool.submit(Callable { ask(it) }) }
        try {
            answers.map { it.get() }
        } catch (stopped: InterruptedException) {
            pool.shutdownNow()
            throw stopped
        }
    }
}

private fun ask(provider: DeviceProvider): Answer =
    try {
        val available = provider.isAvailable()
        val discovery = if (available) provider.discover() else null
        Answer(provider, available, discovery, discovery?.warnings.orEmpty())
    } catch (failure: Exception) {
        Answer(provider, available = true, null, listOf(failure.message ?: failure.javaClass.simpleName))
    }

/** Returns the ids of the devices that were found. */
private fun store(db: Connection, kinds: Set<DeviceKind>, discovery: Discovery, now: Long): Set<String> {
    val known = devices(db)
    val seen = mutableSetOf<String>()
    discovery.devices.forEach { device ->
        val row = known.firstOrNull { samePhone(it, device) } ?: known.firstOrNull { it.id == device.id }
        // The best line of a device comes first, so a second one for the same row adds nothing.
        if (!seen.add(row?.id ?: device.id)) return@forEach
        if (row == null) insert(db, device, now) else update(db, row, device, now)
    }
    known.filter { it.kind in kinds && it.id !in seen && it.nativeId !in discovery.unanswered }
        .forEach { setState(db, it, DeviceState.OFFLINE, now) }
    return seen
}

/** A phone that is not online shows only its cable serial. A row with another id at that address has the hardware serial. */
private fun samePhone(known: Device, found: FoundDevice) =
    found.kind == DeviceKind.ANDROID_REAL && found.state != DeviceState.ONLINE &&
        known.kind == found.kind && known.nativeId == found.nativeId && known.id != found.id

private fun insert(db: Connection, device: FoundDevice, now: Long) = db.execute(
    "INSERT INTO devices(id, kind, native_id, name, os, os_num, state, last_seen) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
    device.id, device.kind.id, device.nativeId, device.name ?: device.nativeId, device.os, device.osNum, device.state.id, now,
)

private fun update(db: Connection, known: Device, device: FoundDevice, now: Long) {
    db.execute(
        "UPDATE devices SET native_id = ?, name = coalesce(?, name), os = coalesce(?, os), os_num = coalesce(?, os_num), last_seen = ? WHERE id = ?",
        device.nativeId, device.name, device.os, device.osNum, now, known.id,
    )
    setState(db, known, device.state, now)
}

/** Only a person takes a device out of service or brings it back. */
private fun setState(db: Connection, known: Device, state: DeviceState, now: Long) {
    if (known.state != state && known.state != DeviceState.OUT_OF_SERVICE) changeState(db, known, state, now)
}

internal fun changeState(db: Connection, known: Device, state: DeviceState, now: Long) {
    db.execute("UPDATE devices SET state = ? WHERE id = ?", state.id, known.id)
    db.record(Event(now, "device_state", known.id, detail = "${known.state.id} to ${state.id}"))
}
