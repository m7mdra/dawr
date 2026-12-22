package dawr.core

data class Device(
    val id: String,
    val kind: String,
    val nativeId: String,
    val name: String,
    val os: String?,
    val state: String,
)

/** An active lease. The secret suffix is never part of it. */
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
)

/** A waiting queue ticket. The secret suffix is never part of it. */
data class Ticket(
    val id: Long,
    val owner: String,
    val ownerKind: String,
    val purpose: String?,
    val want: String,
    val priority: Int,
    val createdAt: Long,
)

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
)
