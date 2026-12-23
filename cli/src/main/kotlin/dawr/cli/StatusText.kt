package dawr.cli

import dawr.core.Status
import dawr.core.duration
import java.time.Clock
import java.time.Instant
import java.time.format.DateTimeFormatter

internal class StatusText(private val clock: Clock) {
    private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(clock.zone)

    fun render(status: Status): String {
        val now = clock.instant().epochSecond
        return listOf(
            section("Devices", listOf("ID", "NAME", "OS", "STATE"), status.devices.map { listOf(it.id, it.name, it.os, it.state.id) }),
            section(
                "Leases",
                listOf("ID", "DEVICE", "OWNER", "PURPOSE", "HELD", "IDLE"),
                status.leases.map {
                    val idle = duration(now - it.lastActivity) + it.idleSecs?.let { limit -> " of ${duration(limit)}" }.orEmpty()
                    val state = when {
                        it.ofPerson -> it.endForPeople(now)
                        !it.confirmed -> "not collected"
                        it.ending -> "ending"
                        it.running -> "running"
                        else -> idle
                    }
                    listOf(it.id, it.deviceId, who(it.owner, it.ownerKind), it.purpose, duration(now - it.grantedAt), state)
                },
            ),
            section(
                "Queue",
                listOf("ID", "OWNER", "WANTS", "WAITING"),
                status.queue.map { listOf(it.id, who(it.owner, it.ownerKind), it.want, duration(now - it.createdAt)) },
            ),
            section(
                "Requests",
                listOf("LEASE", "FROM", "REASON", "WAITING", "SEEN"),
                status.requests.map { listOf(it.leaseId, it.owner, it.reason, duration(now - it.askedAt), if (it.seen) "yes" else "no") },
            ),
            section(
                "Events",
                listOf("TIME", "TYPE", "DEVICE", "LEASE", "TICKET", "OWNER", "DETAIL"),
                status.events.map {
                    listOf(timeFormat.format(Instant.ofEpochSecond(it.ts)), it.type, it.deviceId, it.leaseId, it.ticketId, it.owner, it.detail)
                },
            ),
        ).joinToString("\n\n")
    }

    private fun section(title: String, header: List<String>, rows: List<List<Any?>>): String {
        if (rows.isEmpty()) return "$title\n  none"
        return (listOf(title) + table(header, rows).map { "  $it" }).joinToString("\n")
    }
}
