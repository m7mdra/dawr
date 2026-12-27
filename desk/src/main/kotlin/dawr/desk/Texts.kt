package dawr.desk

import dawr.core.Board
import dawr.core.Card
import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceState
import dawr.core.Event
import dawr.core.Want
import dawr.core.WantedKind
import dawr.core.duration

/** A command that runs longer than this gets a warning. */
const val LONG_RUN_SECS = 2 * 3600L

val Card.isFree get() = lease == null && (device.state == DeviceState.ONLINE || device.state == DeviceState.SHUTDOWN)

fun Card.runsLong(now: Long) = runningSince?.let { now - it > LONG_RUN_SECS } ?: false

fun Card.stateText(): String {
    val lease = lease ?: return when (device.state) {
        DeviceState.ONLINE -> "Free"
        DeviceState.SHUTDOWN -> "Free, shut down"
        DeviceState.OFFLINE -> "Offline"
        DeviceState.UNAUTHORIZED -> "Not authorized"
        DeviceState.OUT_OF_SERVICE -> "Out of service"
    }
    return when {
        lease.ofPerson -> "Yours"
        !lease.confirmed -> "Handed out"
        lease.ending -> "Ending"
        else -> "In use"
    }
}

/** How long the lease is held and how it goes on. */
fun Card.timeText(now: Long): String {
    val lease = checkNotNull(lease)
    val held = "Held ${duration(now - lease.grantedAt)}"
    val rest = when {
        lease.ofPerson -> lease.expiresAt?.let { "${duration(it - now)} left" } ?: "until released"
        !lease.confirmed -> "not collected yet"
        lease.ending -> if (runningSince != null) "free when its command ends" else "free when the device is clear"
        else -> runningSince?.let { "running ${duration(now - it)}" }
            ?: lease.idleSecs?.let { "idle ${duration(now - lease.lastActivity)}, ends in ${duration(lease.lastActivity + it - now)}" }
    }
    return listOfNotNull(held, rest).joinToString(", ")
}

fun Device.describe(): String {
    val kind = when (kind) {
        DeviceKind.ANDROID_EMU -> "emulator"
        DeviceKind.ANDROID_REAL -> "phone"
        DeviceKind.IOS_SIM -> "simulator"
        DeviceKind.IOS_REAL -> "iPhone or iPad"
        DeviceKind.DESKTOP -> "computer"
    }
    return listOfNotNull(os, kind).joinToString(" ")
}

/** The devices that someone holds come first, and the ones that nobody can use last. */
fun Board.byInterest(): List<Card> = cards.sortedBy {
    when {
        it.lease != null -> 0
        it.device.state == DeviceState.ONLINE -> 1
        it.isFree -> 2
        else -> 3
    }
}

class Section(val title: String, val cards: List<Card>) {
    fun summary() = "${cards.size} ${if (cards.size == 1) "device" else "devices"}, ${cards.count { it.isFree }} free"
}

/** Without the empty ones. */
fun Board.sections(): List<Section> {
    val (virtual, real) = byInterest().partition { it.device.kind.canBoot }
    return listOf(Section("Real devices", real), Section("Emulators and simulators", virtual)).filter { it.cards.isNotEmpty() }
}

fun Board.summary(): String {
    val waiting = if (queue.isEmpty()) "nobody waits" else "${queue.size} waiting"
    return "${cards.count { it.isFree }} free, ${cards.count { it.lease != null }} in use, $waiting"
}

fun Board.describe(want: Want): String {
    want.device?.let { text -> return cards.firstOrNull { it.device.id == text }?.device?.name ?: text }
    val platform = when (want.platform) {
        "android" -> "Android"
        "ios" -> "iOS"
        "desktop" -> "desktop"
        else -> null
    }
    val kind = when (want.kind) {
        WantedKind.EMULATOR -> "emulator"
        WantedKind.REAL -> "real device"
        WantedKind.SIM -> "simulator"
        null -> "device"
    }
    val version = want.minOs?.let { if (want.platform == "ios") ", version $it or later" else ", API $it or later" }.orEmpty()
    return "Any " + listOfNotNull(platform, kind).joinToString(" ") + version
}

fun Event.typeText() = type.replace('_', ' ')
