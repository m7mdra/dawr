package dawr.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.sql.Connection

@Serializable
enum class WantedKind(val id: String, internal val kinds: Set<DeviceKind>) {
    @SerialName("emulator")
    EMULATOR("emulator", setOf(DeviceKind.ANDROID_EMU)),
    @SerialName("real")
    REAL("real", setOf(DeviceKind.ANDROID_REAL, DeviceKind.IOS_REAL)),
    @SerialName("sim")
    SIM("sim", setOf(DeviceKind.IOS_SIM)),
}

/** The filters of a claim. A null one accepts every device. */
@Serializable
data class Want(
    val platform: String? = null,
    val kind: WantedKind? = null,
    val device: String? = null,
    @SerialName("min_os") val minOs: Int? = null,
)

/** The lease ends when the process [boundPid] is gone. A ticket does not keep it, so its wait gives it again. */
data class ClaimRequest(val want: Want, val owner: String, val purpose: String?, val idleSecs: Long, val boundPid: Long? = null)

sealed interface ClaimResult {
    /** [key] exists only here. The ledger keeps a hash of its secret. */
    class Granted(val key: HolderKey, val device: Device, val idleSecs: Long) : ClaimResult

    /**
     * [ticket] exists only here, like the key of a lease. [notAsked] says why a claim with an [Ask] did not ask the holder.
     * [late] is true when the person who took the lost lease over has given the device back since, so the ticket has no priority.
     */
    class Queued(val ticket: HolderKey, val position: Int, val notAsked: NotAsked? = null, val late: Boolean = false) : ClaimResult

    class Busy(val held: List<ListedDevice>) : ClaimResult

    /** [unusable] fit the filters but are not online, or did not answer the last look. */
    class NoMatch(val unusable: List<Device>) : ClaimResult
}

/**
 * Takes the first free device that fits, after the queue had its turn. [answered] holds the ids that the last look for
 * devices found. With [queue] a claim that is busy gets a ticket, and with [ask] the holder of the device hears why.
 */
fun Ledger.claim(request: ClaimRequest, answered: Set<String>, now: Long, queue: Boolean = false, ask: Ask? = null): ClaimResult {
    reap(now)
    return write { db ->
        grantQueue(db, answered, now)
        val matches = Matches(db, request.want, answered)
        when {
            matches.free != null -> grant(db, matches.free, request, now)
            matches.held.isEmpty() -> ClaimResult.NoMatch(matches.devices)
            queue -> enqueue(db, request, now, ask, matches.held).also { if (ask != null) updateNews(db) }
            else -> {
                recordBusy(db, request, matches.held, now)
                ClaimResult.Busy(waitingPerDevice(db).let { waiting -> matches.held.map { it.copy(waiting = waiting[it.device.id] ?: 0) } })
            }
        }
    }
}

private fun recordBusy(db: Connection, request: ClaimRequest, held: List<ListedDevice>, now: Long) {
    val holders = held.mapNotNull { it.lease?.owner }.distinct().joinToString(", ")
    val detail = listOfNotNull(request.purpose, "held by $holders").joinToString(", ")
    db.recordOnce(Event(now, "busy", held.singleOrNull()?.device?.id, owner = request.owner, detail = detail))
}

/** The devices that fit [want]. [free] is the first one to take, and running devices come before shut-down ones. */
internal class Matches(db: Connection, want: Want, answered: Set<String>) {
    private val leases = activeLeases(db).associateBy { it.deviceId }
    val devices = fitting(candidates(db), want).map { it.device }
    val held = devices.mapNotNull { device -> leases[device.id]?.let { ListedDevice(device, it) } }
    val free = devices.filter { it.id !in leases && usable(it, answered) }.minByOrNull { it.state != DeviceState.ONLINE }
}

/** The place of a waiting ticket among those that fit a device which it fits too. */
internal fun position(db: Connection, ticketId: Long): Int {
    val candidates = candidates(db)
    fun devices(ticket: Ticket) = fitting(candidates, ticket.wants).map { it.device.id }
    val queue = waitingTickets(db)
    val own = devices(queue.first { it.id == ticketId }).toSet()
    return queue.takeWhile { it.id != ticketId }.count { ticket -> devices(ticket).any { it in own } } + 1
}

/** The free devices that a waiting [ticket] could use instead of the one that it names, the most similar ones first. */
fun Ledger.freeInstead(ticket: HolderKey): List<Device> = read { db ->
    val want = waitingTickets(db).firstOrNull { it.id == ticket.id }?.wants ?: return@read emptyList()
    val candidates = candidates(db)
    val named = fitting(candidates, want).map { it.device.kind }
    val held = activeLeases(db).map { it.deviceId }.toSet()
    fitting(candidates, want.copy(device = null)).map { it.device }
        .filter { device -> device.id !in held && named.any { it.platform == device.kind.platform } }
        .filter { it.state == DeviceState.ONLINE || it.state == DeviceState.SHUTDOWN }
        .sortedWith(compareBy({ it.kind !in named }, { it.state != DeviceState.ONLINE }))
}

internal fun usable(device: Device, answered: Set<String>) = when (device.state) {
    DeviceState.ONLINE, DeviceState.SHUTDOWN -> device.kind.addedByHand || device.id in answered
    else -> false
}

private class Candidate(val device: Device, val osNum: Int?)

private fun candidates(db: Connection): List<Candidate> {
    val osNums = db.query("SELECT id, os_num FROM devices") { row ->
        row.getString("id") to row.getInt("os_num").takeUnless { row.wasNull() }
    }.toMap()
    return devices(db).map { Candidate(it, osNums[it.id]) }
}

private fun fitting(candidates: List<Candidate>, want: Want): List<Candidate> {
    val fitting = candidates.filter {
        (want.platform == null || it.device.kind.platform == want.platform) &&
            (want.kind == null || it.device.kind in want.kind.kinds) &&
            (want.minOs == null || it.osNum != null && it.osNum >= want.minOs)
    }
    val text = want.device ?: return fitting
    // Two names can differ only in case.
    fitting.firstOrNull { it.device.id == text }?.let { return listOf(it) }
    val exact = fitting.filter { with(it.device) { listOf(id, name, nativeId) }.any { full -> full.equals(text, ignoreCase = true) } }
    return exact.ifEmpty { fitting.filter { with(it.device) { listOf(id, name) }.any { full -> full.contains(text, ignoreCase = true) } } }
}

/** The number of tickets that wait for each device, without the devices that nobody waits for. */
internal fun waitingPerDevice(db: Connection): Map<String, Int> {
    val candidates = candidates(db)
    return waitingTickets(db).flatMap { fitting(candidates, it.wants) }.groupingBy { it.device.id }.eachCount()
}

private fun grant(db: Connection, device: Device, request: ClaimRequest, now: Long): ClaimResult.Granted {
    val secret = HolderKey.newSecret()
    val id = db.query(
        """
        INSERT INTO leases(device_id, owner, owner_kind, purpose, granted_at, token_hash, confirmed_at, last_activity, idle_secs, bound_pid)
        VALUES (?, ?, 'agent', ?, ?, ?, ?, ?, ?, ?) RETURNING id
        """.trimIndent(),
        device.id, request.owner, request.purpose, now, HolderKey.hash(secret), now, now, request.idleSecs, request.boundPid,
    ) { it.getLong("id") }.single()
    db.record(Event(now, "granted", device.id, id, owner = request.owner, detail = request.purpose))
    return ClaimResult.Granted(HolderKey(id, secret), device, request.idleSecs)
}
