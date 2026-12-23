package dawr.core

import kotlinx.serialization.json.Json

enum class DeviceKind(val id: String, val platform: String) {
    ANDROID_EMU("android_emu", "android"),
    ANDROID_REAL("android_real", "android"),
    IOS_SIM("ios_sim", "ios"),
    IOS_REAL("ios_real", "ios"),
    DESKTOP("desktop", "desktop"),
    ;

    val canBoot get() = this == ANDROID_EMU || this == IOS_SIM

    /** No source finds these. The others come only from a source, so one device cannot get a second entry by hand. */
    val addedByHand get() = this == DESKTOP

    companion object {
        fun of(id: String) = entries.first { it.id == id }
    }
}

enum class DeviceState(val id: String) {
    ONLINE("online"),
    SHUTDOWN("shutdown"),
    OFFLINE("offline"),
    UNAUTHORIZED("unauthorized"),
    OUT_OF_SERVICE("out_of_service"),
    ;

    companion object {
        fun of(id: String) = entries.first { it.id == id }
    }
}

data class Device(
    val id: String,
    val kind: DeviceKind,
    val nativeId: String,
    val name: String,
    val os: String?,
    val state: DeviceState,
)

/** A device as its tool reports it. A null name or OS is unknown, so the ledger keeps the last known one. */
data class FoundDevice(
    val id: String,
    val kind: DeviceKind,
    val nativeId: String,
    val name: String?,
    val os: String?,
    val osNum: Int?,
    val state: DeviceState,
)

/** What one source found. [unanswered] holds the addresses that did not say which device they are. */
data class Discovery(
    val devices: List<FoundDevice>,
    val warnings: List<String> = emptyList(),
    val unanswered: Set<String> = emptySet(),
)

/** [waiting] is the number of tickets that wait for this device. One that fits several devices counts for each of them. */
data class ListedDevice(val device: Device, val lease: Lease?, val waiting: Int = 0)

/**
 * An active lease. The secret suffix is never part of it. [confirmed] is false until the ticket that got it collects it.
 * An [ending] one gives its device away when its last command exits. Only the lease of a person has a fixed end, [expiresAt].
 */
data class Lease(
    val id: Long,
    val deviceId: String,
    val owner: String,
    val ownerKind: String,
    val purpose: String?,
    val grantedAt: Long,
    val lastActivity: Long,
    val idleSecs: Long?,
    val ending: Boolean,
    val confirmed: Boolean,
    val running: Boolean,
    val boundPid: Long? = null,
    val expiresAt: Long? = null,
) {
    val ofPerson get() = ownerKind == "human"
}

/** A waiting queue ticket. The secret suffix is never part of it. */
data class Ticket(
    val id: Long,
    val owner: String,
    val ownerKind: String,
    val purpose: String?,
    val want: String,
    val priority: Int,
    val createdAt: Long,
) {
    val wants: Want get() = Json.decodeFromString(want)
}

data class Event(
    val ts: Long,
    val type: String,
    val deviceId: String? = null,
    val leaseId: Long? = null,
    val ticketId: Long? = null,
    val owner: String? = null,
    val detail: String? = null,
)

data class Status(
    val devices: List<Device>,
    val leases: List<Lease>,
    val queue: List<Ticket>,
    val events: List<Event>,
    val requests: List<Request>,
)
