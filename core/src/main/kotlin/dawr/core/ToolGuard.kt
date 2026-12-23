package dawr.core

import java.sql.Connection

/**
 * Says why the [agent] may not use the devices that a [tool] of an MCP server names, or returns null. The [names] are the
 * ones that the tool uses. A call that passes is use of the lease. This ends no lease, because it runs before every call.
 */
fun Ledger.toolDenial(agent: AgentRef?, tool: String, names: Set<String>, now: Long): String? {
    val (held, known) = read { db -> heldBy(db, agent, now) to devices(db) }
    // A name that fits two devices does not say which one the tool would use.
    val named = names.associateWith { name -> known.filter { it.answersTo(name) }.singleOrNull() }
    val mine = named.mapValues { (_, device) -> held.firstOrNull { it.deviceId == device?.id } }
    val missing = mine.entries.firstOrNull { it.value == null }?.key
    if (missing != null) return noToolLease(tool, missing, named[missing])
    // The agent has the lease, so a busy ledger is no reason to stop it.
    runCatching { mine.values.filterNotNull().distinctBy { it.id }.forEach { noteUse(it, tool, now) } }
    return null
}

/** What the agent reads. Its first sentence goes into the event log. */
fun noToolLease(tool: String, name: String, device: Device?): String {
    val claim = "--owner \"YOUR NAME\" --purpose \"YOUR TASK\"`, then `dawr renew LEASE`, which shows the guard that the lease is yours."
    val end = "If you have its lease already, the second command is enough. Do not work around this."
    if (device != null) return "No lease for `$tool` on ${device.id}. Run `dawr claim --device ${device.id} $claim $end"
    val shown = shorten(hideSecrets(name.replace(Regex("\\s+"), " ")), SHOWN_CHARS)
    return "No lease for `$tool` on $shown, a device that Dawr does not know. Run `dawr list` to find its id, then `dawr claim --device ID $claim Do not work around this."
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
