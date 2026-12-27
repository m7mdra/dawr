package dawr.core

import kotlinx.serialization.json.Json
import java.sql.Connection

// The actions of the person at the computer. Only the app and `dawr ui` call them, and agents may use neither.

/** The device, lease or ticket has changed since the person saw it. */
class ActionRefusedException(message: String) : Exception(message)

/** An agent reads this when a person ended its lease or its ticket. [place] is where they did it. */
private fun byPerson(place: String) = "by a person in $place"

/** Gives a free device to a [person], until they release it or for [lengthSecs]. The queue goes first, as it does for agents. */
fun Ledger.claimAsPerson(deviceId: String, person: String, purpose: String?, lengthSecs: Long?, answered: Set<String>, now: Long): Lease {
    reap(now)
    // A refusal takes back what happens in the transaction below.
    grantQueue(answered, now)
    return write { db ->
        grantQueue(db, answered, now)
        val device = device(db, deviceId)
        refuseIfHeld(db, device)
        if (!usable(device, answered)) {
            val state = device.state.id.replace('_', ' ')
            refuse(if (device.state == DeviceState.ONLINE || device.state == DeviceState.SHUTDOWN) "${device.name} did not answer the last look." else "${device.name} is $state.")
        }
        val id = db.query(
            """
            INSERT INTO leases(device_id, owner, owner_kind, purpose, granted_at, confirmed_at, last_activity, expires_at)
            VALUES (?, ?, 'human', ?, ?, ?, ?, ?) RETURNING id
            """.trimIndent(),
            device.id, person, purpose, now, now, now, lengthSecs?.let { now + it },
        ) { it.getLong("id") }.single()
        db.record(Event(now, "granted", device.id, id, owner = person, detail = purpose))
        activeLeases(db).first { it.id == id }
    }
}

/** Puts a [person] in the queue for one device. When it is free by now, they get it at once. */
fun Ledger.queueAsPerson(deviceId: String, person: String, purpose: String?, answered: Set<String>, now: Long): Ticket {
    reap(now)
    return write { db ->
        val device = device(db, deviceId)
        if (ticketOfPerson(db, deviceId) != null) refuse("You already wait for ${device.name}.")
        enqueuePerson(db, deviceId, person, purpose, now).also { grantQueue(db, answered, now) }
    }
}

/** A running command may finish. The device is free after that. */
fun Ledger.releaseAsPerson(leaseId: Long, now: Long, place: String = "the app") = ending(leaseId, now) { db, lease ->
    if (lease.ending) refuse("Lease $leaseId is already ending.")
    if (lease.ofPerson) sayYes(db, leaseId)
    end(db, lease, "released", now, byPerson(place).takeUnless { lease.ofPerson })
}

/** A running command stops, and `dawr exec` shows [message]. The device stays held until then. */
fun Ledger.revoke(leaseId: Long, message: String?, now: Long) = ending(leaseId, now) { db, lease -> end(db, lease, "revoked", now, message) }

/** Revokes a lease and gives its device to a [person] before anyone who waits, as soon as a running command has stopped. */
fun Ledger.takeOver(leaseId: Long, person: String, message: String?, answered: Set<String>, now: Long) {
    ending(leaseId, now) { db, lease ->
        end(db, lease, "taken_over", now, message)
        val ticket = ticketOfPerson(db, lease.deviceId) ?: enqueuePerson(db, lease.deviceId, person, null, now)
        putInFront(db, ticket.id)
    }
    grantQueue(answered, now)
}

/** Nothing slow comes before [end], so the running command stops at once. That is why this does not [reap]. */
private fun Ledger.ending(leaseId: Long, now: Long, end: (Connection, Lease) -> Unit) {
    write { db -> end(db, lease(db, leaseId)) }
    finish(leaseId, now)
}

/** Says no to whoever asks for the device of a person. */
fun Ledger.declineAsPerson(leaseId: Long, message: String, now: Long): Request = write { db ->
    try {
        decline(db, lease(db, leaseId), message, now)
    } catch (nobody: NoRequestException) {
        refuse(checkNotNull(nobody.message))
    }
}

/** Hides a free device from every claim. */
fun Ledger.takeOutOfService(deviceId: String, now: Long) {
    reap(now)
    write { db ->
        val device = device(db, deviceId)
        refuseIfHeld(db, device)
        changeState(db, device, DeviceState.OUT_OF_SERVICE, now)
    }
}

/** The next look finds the state of the device. No look finds one that was added by hand. */
fun Ledger.restore(deviceId: String, now: Long) = write { db ->
    val device = device(db, deviceId)
    if (device.state != DeviceState.OUT_OF_SERVICE) refuse("${device.name} is not out of service.")
    changeState(db, device, if (device.kind.addedByHand) DeviceState.ONLINE else DeviceState.OFFLINE, now)
}

fun Ledger.cancelAsPerson(ticketId: Long, now: Long, place: String = "the app") = write { db -> cancel(db, waitingTicket(db, ticketId), byPerson(place), now) }

/** The event that tells which tickets a person moved. */
internal const val MOVED_TO_FRONT = "moved_to_front"

fun Ledger.moveToFront(ticketId: Long, now: Long) = write { db ->
    val ticket = waitingTicket(db, ticketId)
    putInFront(db, ticketId)
    db.record(Event(now, MOVED_TO_FRONT, ticketId = ticketId, owner = ticket.owner))
}

private fun putInFront(db: Connection, ticketId: Long) =
    db.execute("UPDATE tickets SET priority = (SELECT max(priority) + 1 FROM tickets WHERE status = 'waiting') WHERE id = ?", ticketId)

private fun enqueuePerson(db: Connection, deviceId: String, person: String, purpose: String?, now: Long): Ticket {
    val want = Json.encodeToString(Want(device = deviceId))
    // Nobody gets the secret, so no command can use the ticket.
    val ticket = db.query(
        """
        INSERT INTO tickets(owner, owner_kind, purpose, want, created_at, token_hash, status)
        VALUES (?, 'human', ?, ?, ?, ?, 'waiting') RETURNING *
        """.trimIndent(),
        person, purpose, want, now, HolderKey.hash(HolderKey.newSecret()), map = ::ticket,
    ).single()
    db.record(Event(now, "queued", ticketId = ticket.id, owner = person, detail = purpose))
    return ticket
}

/** Shows in the event log that [person] did something in `dawr ui`. The action itself has its own event. */
fun Ledger.noteUseOfTerminal(action: String, person: String, deviceId: String?, leaseId: Long?, ticketId: Long?, now: Long) = write { db ->
    val device = deviceId ?: leaseId?.let { id -> db.query("SELECT device_id FROM leases WHERE id = ?", id) { it.getString("device_id") }.firstOrNull() }
    db.record(Event(now, "used_dawr_ui", device, leaseId, ticketId, person, action))
}

internal fun ticketOfPerson(db: Connection, deviceId: String) =
    waitingTickets(db).firstOrNull { it.ownerKind == "human" && it.wants.device == deviceId }

private fun device(db: Connection, id: String) = devices(db).firstOrNull { it.id == id } ?: refuse("There is no device $id.")

private fun lease(db: Connection, id: Long) = activeLeases(db).firstOrNull { it.id == id } ?: refuse("Lease $id has ended.")

private fun waitingTicket(db: Connection, id: Long) = waitingTickets(db).firstOrNull { it.id == id } ?: refuse("Ticket $id does not wait any more.")

private fun refuseIfHeld(db: Connection, device: Device) {
    activeLeases(db).firstOrNull { it.deviceId == device.id }?.let { refuse("${it.owner} holds ${device.name}.") }
}

private fun refuse(message: String): Nothing = throw ActionRefusedException(message)
