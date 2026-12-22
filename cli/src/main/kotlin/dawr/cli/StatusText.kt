package dawr.cli

import dawr.core.Status
import java.time.Clock
import java.time.Instant
import java.time.format.DateTimeFormatter

internal class StatusText(private val clock: Clock) {
    private val controlCharacters = Regex("\\p{Cntrl}+")
    private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(clock.zone)

    fun render(status: Status): String {
        val now = clock.instant().epochSecond
        return listOf(
            section("Devices", listOf("ID", "NAME", "OS", "STATE"), status.devices.map { listOf(it.id, it.name, it.os, it.state) }),
            section(
                "Leases",
                listOf("ID", "DEVICE", "OWNER", "PURPOSE", "HELD", "IDLE"),
                status.leases.map {
                    val idle = duration(now - it.lastActivity) + it.idleSecs?.let { limit -> " of ${duration(limit)}" }.orEmpty()
                    listOf(it.id, it.deviceId, it.owner, it.purpose, duration(now - it.grantedAt), if (it.ending) "ending" else idle)
                },
            ),
            section(
                "Queue",
                listOf("ID", "OWNER", "WANTS", "WAITING"),
                status.queue.map { listOf(it.id, it.owner, it.want, duration(now - it.createdAt)) },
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
        val cells = listOf(header) + rows.map { row -> row.map { it?.toString()?.replace(controlCharacters, " ") ?: "-" } }
        val widths = header.indices.map { column -> cells.maxOf { it[column].length } }
        val lines = cells.map { row -> row.mapIndexed { column, cell -> cell.padEnd(widths[column]) }.joinToString("  ").trimEnd() }
        return (listOf(title) + lines.map { "  $it" }).joinToString("\n")
    }

    private fun duration(seconds: Long): String = when {
        seconds < 60 -> "${seconds.coerceAtLeast(0)}s"
        seconds < 3600 -> "${seconds / 60}m"
        else -> "${seconds / 3600}h ${seconds % 3600 / 60}m"
    }
}
