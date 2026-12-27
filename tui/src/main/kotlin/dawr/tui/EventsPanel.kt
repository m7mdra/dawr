package dawr.tui

import dawr.core.Board
import dawr.core.Event
import dawr.desk.FEW_EVENTS
import dawr.desk.typeText
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What has happened, the newest first. On the full screen a person can scroll to older events. */
internal class EventsPanel(private val zone: ZoneId) {
    private var events = emptyList<Event>()
    private var names = emptyMap<String, String>()

    /** The event at the top of the full screen, and how many of its lines are above it. */
    private var first = 0
    private var above = 0
    private var rows = 1
    private var columns = 76

    /** How many events the full screen needs. It grows while a person scrolls. */
    var wanted = FEW_EVENTS
        private set

    fun arrange(board: Board) {
        // Someone who reads older events keeps them on the screen when new ones come.
        val newest = events.firstOrNull()
        if (newest != null && (first > 0 || above > 0)) first += board.events.indexOf(newest).coerceAtLeast(0)
        events = board.events
        names = board.cards.associate { it.device.id to it.device.name }
        stopAtEnd()
    }

    /** Back to the newest events. */
    fun reset() {
        first = 0
        above = 0
        wanted = FEW_EVENTS
    }

    /** Returns false for a key that does not scroll. */
    fun move(key: Key): Boolean {
        when (key) {
            Key.Named.UP -> scroll(-1)
            Key.Named.DOWN -> scroll(1)
            Key.Named.PAGE_UP -> scroll(1 - rows)
            Key.Named.PAGE_DOWN -> scroll(rows - 1)
            Key.Named.HOME -> scrollTo(0)
            Key.Named.END -> scrollTo(events.size)
            else -> return false
        }
        return true
    }

    private fun scroll(lines: Int) {
        above += lines
        while (above < 0 && first > 0) above += height(--first)
        above = above.coerceAtLeast(0)
        while (first < events.lastIndex && above >= height(first)) above -= height(first++)
        stopAtEnd()
    }

    private fun scrollTo(event: Int) {
        first = event
        above = 0
        stopAtEnd()
    }

    /** The oldest event does not go above the lower edge. */
    private fun stopAtEnd() {
        var index = events.size
        var left = rows
        while (left > 0 && index > 0) left -= height(--index)
        val most = (-left).coerceAtLeast(0)
        if (first > index || first == index && above > most) {
            first = index
            above = most
        }
    }

    private fun height(event: Int) = lines(events[event]).size

    fun draw(canvas: Canvas, area: Area, focused: Boolean) {
        area.frame(canvas, "Events", focused)
        area.fill(canvas, events.take(area.rows).map(::line).ifEmpty { NOTHING })
    }

    fun drawFull(canvas: Canvas, area: Area) {
        rows = area.rows
        columns = area.columns
        stopAtEnd()
        val lines = mutableListOf<List<Span>>()
        var next = first
        while (next < events.size && lines.size - above < rows) lines += lines(events[next++])
        val older = events.size - next
        val right = if (older > 0) "\u2193 more" else if (events.size >= MOST) "the last $MOST events" else ""
        area.frame(canvas, if (first > 0) "Events, $first newer" else "Events", focused = true, right)
        area.fill(canvas, lines.drop(above).ifEmpty { NOTHING })
        if (events.size >= wanted && older < AHEAD) wanted = (wanted + MORE).coerceAtMost(MOST)
    }

    private fun line(event: Event) = listOf(
        Span(clock.format(event.time()), Style.MUTED),
        Span("  ${event.typeText().padEnd(SHORT_TYPE)}"),
        Span(" ${text(event)}", Style.MUTED),
    )

    /** The whole text of the [event], next to its type or below it. */
    private fun lines(event: Event): List<List<Span>> {
        val start = listOf(Span(date.format(event.time()), Style.MUTED), Span("  ${event.typeText().padEnd(LONG_TYPE)}  ", Style.BOLD))
        val indent = start.sumOf { it.text.length }
        if (columns - indent < LEAST_TEXT) return listOf(start) + wrap(text(event), columns - 2).map { listOf(Span("  $it")) }
        return wrap(text(event), columns - indent).ifEmpty { listOf("") }
            .mapIndexed { index, line -> (if (index == 0) start else listOf(Span(" ".repeat(indent)))) + Span(line) }
    }

    private fun text(event: Event) = listOfNotNull(names[event.deviceId], event.owner, event.detail).joinToString("  ")

    private fun Event.time() = Instant.ofEpochSecond(ts).atZone(zone)

    private companion object {
        val NOTHING = listOf(listOf(Span("Nothing has happened yet.", Style.MUTED)))
        val clock: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        val date: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        const val SHORT_TYPE = 14
        const val LONG_TYPE = 16
        const val LEAST_TEXT = 30

        /** More events are read when fewer than this are below the screen. */
        const val AHEAD = 300
        const val MORE = 1_000
        const val MOST = 10_000
    }
}
