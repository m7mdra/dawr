package dawr.cli

import dawr.core.ClaimResult
import dawr.core.Device
import dawr.core.Lease
import dawr.core.ListedDevice
import dawr.core.Request
import dawr.core.Status
import dawr.core.Ticket
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNamingStrategy

@OptIn(ExperimentalSerializationApi::class)
private val json = Json { namingStrategy = JsonNamingStrategy.SnakeCase }

internal fun Status.toJson(): String = json.encodeToString(
    StatusJson(
        devices = devices.map(::deviceJson),
        leases = leases.map(::leaseJson),
        queue = queue.map { TicketJson(it.id, it.owner, it.ownerKind, it.purpose, Json.parseToJsonElement(it.want), it.priority, it.createdAt) },
        requests = requests.map(::requestJson),
        events = events.map { EventJson(it.ts, it.type, it.deviceId, it.leaseId, it.ticketId, it.owner, it.detail) },
    ),
)

internal fun List<ListedDevice>.toJson(): String = json.encodeToString(
    ListJson(
        map { (device, lease, waiting) ->
            ListedDeviceJson(device.id, device.kind.id, device.nativeId, device.name, device.os, device.state.id, lease?.let(::leaseJson), waiting)
        },
    ),
)

internal fun Device.toJson(): String = json.encodeToString(deviceJson(this))

internal fun ClaimResult.Granted.toJson(): String = json.encodeToString(GrantedJson(key.toString(), deviceJson(device), idleSecs))

internal fun ClaimResult.Queued.toJson(): String = json.encodeToString(QueuedJson(ticket.toString(), position))

internal fun Ticket.toCancelledJson(): String = json.encodeToString(CancelledJson(id, "cancelled"))

internal fun Lease.toJson(): String = json.encodeToString(leaseJson(this))

internal fun Lease.toReleasedJson(): String = json.encodeToString(ReleasedJson(id, deviceId, "released", ending))

internal fun notedJson(leaseId: Long, note: String): String = json.encodeToString(NotedJson(leaseId, note))

/** Null when nobody asks. */
internal fun Request?.toJson(): String = json.encodeToString(HolderRequestJson(this?.let(::requestJson)))

private fun requestJson(request: Request) = with(request) { RequestJson(leaseId, ticketId, owner, reason, askedAt, seen, declined) }

private fun deviceJson(device: Device) = with(device) { DeviceJson(id, kind.id, nativeId, name, os, state.id) }

private fun leaseJson(lease: Lease) = with(lease) { LeaseJson(id, deviceId, owner, ownerKind, purpose, grantedAt, lastActivity, idleSecs, expiresAt, ending, confirmed, running) }

@Serializable
private data class GrantedJson(val lease: String, val device: DeviceJson, val idleSecs: Long)

@Serializable
private data class QueuedJson(val ticket: String, val position: Int)

@Serializable
private data class CancelledJson(val id: Long, val status: String)

@Serializable
private data class ReleasedJson(val id: Long, val deviceId: String, val endReason: String, val ending: Boolean)

@Serializable
private data class NotedJson(val leaseId: Long, val note: String)

@Serializable
private data class ListJson(val devices: List<ListedDeviceJson>)

@Serializable
private data class ListedDeviceJson(
    val id: String,
    val kind: String,
    val nativeId: String,
    val name: String,
    val os: String?,
    val state: String,
    val lease: LeaseJson?,
    val waiting: Int,
)

@Serializable
private data class StatusJson(
    val devices: List<DeviceJson>,
    val leases: List<LeaseJson>,
    val queue: List<TicketJson>,
    val requests: List<RequestJson>,
    val events: List<EventJson>,
)

@Serializable
private data class DeviceJson(
    val id: String,
    val kind: String,
    val nativeId: String,
    val name: String,
    val os: String?,
    val state: String,
)

@Serializable
private data class LeaseJson(
    val id: Long,
    val deviceId: String,
    val owner: String,
    val ownerKind: String,
    val purpose: String?,
    val grantedAt: Long,
    val lastActivity: Long,
    val idleSecs: Long?,
    val expiresAt: Long?,
    val ending: Boolean,
    val confirmed: Boolean,
    val running: Boolean,
)

@Serializable
private data class TicketJson(
    val id: Long,
    val owner: String,
    val ownerKind: String,
    val purpose: String?,
    val want: JsonElement,
    val priority: Int,
    val createdAt: Long,
)

@Serializable
private data class HolderRequestJson(val request: RequestJson?)

@Serializable
private data class RequestJson(
    val leaseId: Long,
    val ticketId: Long,
    val owner: String,
    val reason: String,
    val askedAt: Long,
    val seen: Boolean,
    val declined: String?,
)

@Serializable
private data class EventJson(
    val ts: Long,
    val type: String,
    val deviceId: String?,
    val leaseId: Long?,
    val ticketId: Long?,
    val owner: String?,
    val detail: String?,
)
