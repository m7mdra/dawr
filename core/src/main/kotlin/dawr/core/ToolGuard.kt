package dawr.core

import java.sql.Connection

/**
 * The devices that a call of an MCP tool uses: the ones that it [names], or else any device of the [kinds]. That is also
 * enough for a name that Dawr does not know. With a [parameter], the tool could name its device there and has to do it.
 */
class DeviceUse(val names: Set<String> = emptySet(), val kinds: Set<DeviceKind> = emptySet(), val parameter: String? = null)

/**
 * Says why the [agent] may not call a [tool] of an MCP server, or returns null. A call that passes is use of the lease.
 * This ends no lease, because it runs before every call.
 */
fun Ledger.toolDenial(agent: AgentRef?, tool: String, use: DeviceUse, now: Long): String? {
    val (held, known) = read { db -> heldBy(db, agent, now) to devices(db) }
    // A name that fits two devices does not say which one the tool would use.
    val named = use.names.associateWith { name -> known.filter { it.answersTo(name) }.singleOrNull() }
    val mine = named.mapValues { (_, device) -> held.firstOrNull { it.deviceId == device?.id } }
    val missing = mine.entries.firstOrNull { (name, lease) -> lease == null && (use.kinds.isEmpty() || named[name] != null) }?.key
    if (missing != null) return noToolLease(tool, missing, named[missing])
    val leased = mine.values.filterNotNull().ifEmpty { held.filter { lease -> known.any { it.id == lease.deviceId && it.kind in use.kinds } } }.distinctBy { it.id }
    if (leased.isEmpty()) return noToolLease(tool, use)
    if (use.parameter != null) {
        val value = leased.singleOrNull()?.let { lease -> known.first { it.id == lease.deviceId }.nativeId }
        return "`$tool` can use another device. Name the leased one with ${use.parameter}${value?.let { ", which is $it" }.orEmpty()}."
    }
    // The agent has the lease, so a busy ledger is no reason to stop it.
    runCatching { leased.forEach { noteUse(it, tool, now) } }
    return null
}

/** For a tool that says nothing about its device, or for a ledger that does not exist yet. */
fun noToolLease(tool: String, use: DeviceUse): String {
    if (use.names.isNotEmpty() && use.kinds.isEmpty()) return noToolLease(tool, use.names.first(), null)
    val platform = use.kinds.map { it.platform }.filter { it != DeviceKind.DESKTOP.platform }.distinct().singleOrNull()?.let { "--platform $it " }.orEmpty()
    val kind = WantedKind.entries.firstOrNull { it.kinds.containsAll(use.kinds) }?.let { "--kind ${it.id} " }.orEmpty()
    return "No lease for `$tool`. Run `dawr claim $platform$kind$HOW_TO_CLAIM $ALREADY_LEASED"
}

/** What the agent reads. Its first sentence goes into the event log. */
fun noToolLease(tool: String, name: String, device: Device?): String {
    if (device != null) return "No lease for `$tool` on ${device.id}. Run `dawr claim --device ${device.id} $HOW_TO_CLAIM $ALREADY_LEASED"
    val shown = shorten(hideSecrets(name.replace(Regex("\\s+"), " ")), SHOWN_CHARS)
    return "No lease for `$tool` on $shown, a device that Dawr does not know. Run `dawr list` to find its id, then `dawr claim --device ID $HOW_TO_CLAIM Do not work around this."
}

private fun heldBy(db: Connection, agent: AgentRef?, now: Long): List<Lease> {
    if (agent == null) return emptyList()
    val ids = db.query("SELECT id FROM leases WHERE ended_at IS NULL AND session_id = ? AND agent_id IS ?", agent.session, agent.agent) { it.getLong("id") }
    val unused = unusedLeases(db, now).map { (lease, _) -> lease.id }
    return activeLeases(db).filter { it.id in ids && it.id !in unused && !it.ending }
}

private fun Ledger.noteUse(lease: Lease, tool: String, now: Long) {
    val seen = "SELECT id FROM events WHERE lease_id = ? AND type = 'tool' AND detail = ?"
    val isNew = read { db -> db.query(seen, lease.id, tool) { it.getLong("id") }.isEmpty() }
    if (!isNew && lease.lastActivity >= now) return
    write { db ->
        db.execute("UPDATE leases SET last_activity = ? WHERE id = ? AND ended_at IS NULL", now, lease.id)
        if (isNew) db.record(Event(now, "tool", lease.deviceId, lease.id, owner = lease.owner, detail = tool))
    }
}

/**
 * adb has several names for one phone. The one for Wi-Fi holds its serial number, such as `adb-SERIAL-aBcDeF._adb-tls-connect._tcp`.
 * The ledger keeps the last address of a device that is gone, and another one can have it now.
 */
private fun Device.answersTo(name: String): Boolean {
    val ownName = id.removePrefix("android:avd:").removePrefix("android:").removePrefix("ios:")
    return state == DeviceState.ONLINE && name.equals(nativeId, ignoreCase = true) || name.equals(ownName, ignoreCase = true) ||
        Regex("adb-${Regex.escape(ownName)}(-[^-.]*)?\\._adb.*", RegexOption.IGNORE_CASE).matches(name)
}

private const val SHOWN_CHARS = 120
private const val HOW_TO_CLAIM = "--owner \"YOUR NAME\" --purpose \"YOUR TASK\"`, then `dawr renew LEASE`, which shows the guard that the lease is yours."
private const val ALREADY_LEASED = "If you have its lease already, the second command is enough. Do not work around this."
