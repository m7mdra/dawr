package dawr.core

import java.sql.Connection
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class NativeIdTakenException(nativeId: String, deviceId: String) :
    Exception("$nativeId is already registered as $deviceId.")

/** Asks every source at once, stores what they found and returns one line per problem. */
fun Ledger.refreshDevices(providers: List<DeviceProvider>, now: Long): List<String> {
    // The tools can take seconds, so they run before the transaction.
    val answers = askAll(providers)
    write { db -> answers.forEach { (provider, discovery) -> store(db, provider.kinds, discovery, now) } }
    return answers.flatMap { (provider, discovery) ->
        discovery.warnings.map { "${provider.name}: ${it.replace(Regex("\\s+"), " ")}" }
    }
}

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

private fun askAll(providers: List<DeviceProvider>): List<Pair<DeviceProvider, Discovery>> {
    if (providers.isEmpty()) return emptyList()
    return Executors.newFixedThreadPool(providers.size).use { pool ->
        providers.map { provider -> provider to pool.submit(Callable { ask(provider) }) }
            .mapNotNull { (provider, answer) -> answer.get()?.let { provider to it } }
    }
}

/** Null when this machine lacks the source. */
private fun ask(provider: DeviceProvider): Discovery? =
    try {
        if (provider.isAvailable()) provider.discover() else null
    } catch (failure: Exception) {
        Discovery(emptyList(), listOf(failure.message ?: failure.javaClass.simpleName))
    }

private fun store(db: Connection, kinds: Set<DeviceKind>, discovery: Discovery, now: Long) {
    val known = devices(db).associateBy { it.id }
    discovery.devices.forEach { device -> known[device.id]?.let { update(db, it, device, now) } ?: insert(db, device, now) }
    if (discovery.warnings.isNotEmpty()) return
    val present = discovery.devices.map { it.id }.toSet()
    known.values.filter { it.kind in kinds && it.id !in present }.forEach { setState(db, it, DeviceState.OFFLINE, now) }
}

private fun insert(db: Connection, device: FoundDevice, now: Long) = db.execute(
    "INSERT INTO devices(id, kind, native_id, name, os, os_num, state, last_seen) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
    device.id, device.kind.id, device.nativeId, device.name ?: device.nativeId, device.os, device.osNum, device.state.id, now,
)

private fun update(db: Connection, known: Device, device: FoundDevice, now: Long) {
    db.execute(
        "UPDATE devices SET native_id = ?, name = coalesce(?, name), os = coalesce(?, os), os_num = coalesce(?, os_num), last_seen = ? WHERE id = ?",
        device.nativeId, device.name, device.os, device.osNum, now, device.id,
    )
    setState(db, known, device.state, now)
}

/** Only a person takes a device out of service or brings it back. */
private fun setState(db: Connection, known: Device, state: DeviceState, now: Long) {
    if (known.state == state || known.state == DeviceState.OUT_OF_SERVICE) return
    db.execute("UPDATE devices SET state = ? WHERE id = ?", state.id, known.id)
    db.record(Event(now, "device_state", known.id, detail = "${known.state.id} to ${state.id}"))
}
