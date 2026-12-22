package dawr.cli

import dawr.core.Status
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNamingStrategy

@OptIn(ExperimentalSerializationApi::class)
private val json = Json { namingStrategy = JsonNamingStrategy.SnakeCase }

internal fun Status.toJson(): String = json.encodeToString(
    StatusJson(
        devices = devices.map { DeviceJson(it.id, it.kind, it.nativeId, it.name, it.os, it.state) },
        leases = leases.map {
            LeaseJson(it.id, it.deviceId, it.owner, it.ownerKind, it.purpose, it.grantedAt, it.lastActivity, it.idleSecs, it.ending)
        },
        queue = queue.map { TicketJson(it.id, it.owner, it.ownerKind, it.purpose, Json.parseToJsonElement(it.want), it.priority, it.createdAt) },
        events = events.map { EventJson(it.ts, it.type, it.deviceId, it.leaseId, it.ticketId, it.owner, it.detail) },
    ),
)

@Serializable
private data class StatusJson(
    val devices: List<DeviceJson>,
    val leases: List<LeaseJson>,
    val queue: List<TicketJson>,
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
    val ending: Boolean,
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
private data class EventJson(
    val ts: Long,
    val type: String,
    val deviceId: String?,
    val leaseId: Long?,
    val ticketId: Long?,
    val owner: String?,
    val detail: String?,
)
