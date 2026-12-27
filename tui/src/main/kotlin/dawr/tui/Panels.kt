package dawr.tui

import dawr.core.Board
import dawr.core.Event
import dawr.core.Ticket
import dawr.core.duration
import dawr.desk.describe
import dawr.desk.typeText
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The queue and the events below the cards. */
internal class Panels(private val zone: ZoneId) {
    var shown = true
    private var wantedHeight = 10

    private var board = Board(emptyList(), emptyList(), emptyList())
    private var ticket: Long? = null
    private var row = 0
    private var firstEvent = 0
    private var eventRows = 1

    /** Null when nobody waits. */
    val selected: Ticket? get() = board.queue.getOrNull(row)
    val selectedIsFirst get() = row == 0

    fun arrange(board: Board) {
        // Someone who reads older events keeps them on the screen when new ones come.
        val newest = this.board.events.firstOrNull()
        if (firstEvent > 0 && newest != null) firstEvent += board.events.indexOf(newest).coerceAtLeast(0)
        this.board = board
        val found = board.queue.indexOfFirst { it.id == ticket }
        select(if (found >= 0) found else row)
        scroll(0)
    }

    fun grow(rows: Int) {
        wantedHeight = (wantedHeight + rows).coerceIn(LEAST_HEIGHT, MOST_HEIGHT)
    }

    /** What is left of [room] when the cards have enough. A [focused] panel shows on a low screen as well. */
    fun height(room: Int, focused: Boolean): Int = when {
        !shown -> 0
        room >= LEAST_CARDS + LEAST_HEIGHT -> wantedHeight.coerceAtMost(room - LEAST_CARDS)
        else -> if (focused) room else 0
    }

    private fun select(wanted: Int) {
        row = wanted.coerceIn(0, board.queue.lastIndex.coerceAtLeast(0))
        ticket = selected?.id
    }

    fun moveInQueue(key: Key): Boolean {
        select(moved(key, row, TICKET_PAGE, board.queue.lastIndex) ?: return false)
        return true
    }

    fun moveInEvents(key: Key): Boolean {
        firstEvent = moved(key, firstEvent, eventRows, board.events.size) ?: return false
        scroll(0)
        return true
    }

    private fun moved(key: Key, from: Int, page: Int, last: Int): Int? = when (key) {
        Key.Named.UP -> from - 1
        Key.Named.DOWN -> from + 1
        Key.Named.PAGE_UP -> from - page
        Key.Named.PAGE_DOWN -> from + page
        Key.Named.HOME -> 0
        Key.Named.END -> last
        else -> null
    }

    private fun scroll(steps: Int) {
        firstEvent = (firstEvent + steps).coerceIn(0, (board.events.size - eventRows).coerceAtLeast(0))
    }

    fun draw(canvas: Canvas, y: Int, height: Int, now: Long, focus: Focus) {
        val queueWidth = (canvas.width * 2 / 5).coerceAtLeast(minOf(LEAST_WIDTH, canvas.width / 2))
        drawQueue(canvas, y, queueWidth, height, now, focus == Focus.QUEUE)
        drawEvents(canvas, queueWidth + 1, y, canvas.width - queueWidth - 1, height, focus == Focus.EVENTS)
    }

    private fun drawQueue(canvas: Canvas, y: Int, width: Int, height: Int, now: Long, focused: Boolean) {
        frame(canvas, 0, y, width, height, "Queue", focused)
        if (board.queue.isEmpty()) return centered(canvas, 0, y, width, "Nobody waits for a device.")
        val fits = ((height - 2) / 2).coerceAtLeast(1)
        val first = (row - fits + 1).coerceAtLeast(0)
        board.queue.drop(first).take(fits).forEachIndexed { index, ticket ->
            val line = y + 1 + index * 2
            val mark = if (focused && ticket == selected) "\u203A " else "  "
            val ofPerson = ticket.ownerKind == "human"
            val style = Style(Color.PERSON.takeIf { ofPerson }, bold = true)
            canvas.put(1, line, listOf(Span(mark, Style.BOLD), Span(if (ofPerson) "You" else ticket.owner, style)), width - 2)
            if (index * 2 + 1 < height - 2) canvas.put(3, line + 1, "${board.describe(ticket.wants)}, waiting ${duration(now - ticket.createdAt)}", Style.MUTED, width - 4)
        }
    }

    private fun drawEvents(canvas: Canvas, x: Int, y: Int, width: Int, height: Int, focused: Boolean) {
        frame(canvas, x, y, width, height, if (firstEvent > 0) "Events, $firstEvent newer" else "Events", focused)
        if (board.events.isEmpty()) return centered(canvas, x, y, width, "Nothing has happened yet.")
        eventRows = (height - 2).coerceAtLeast(1)
        scroll(0)
        val names = board.cards.associate { it.device.id to it.device.name }
        board.events.drop(firstEvent).take(eventRows).forEachIndexed { index, event -> canvas.put(x + 2, y + 1 + index, line(event, names[event.deviceId]), width - 4) }
    }

    private fun line(event: Event, device: String?) = listOf(
        Span(clockTime.format(Instant.ofEpochSecond(event.ts).atZone(zone)), Style.MUTED),
        Span("  ${event.typeText().padEnd(EVENT_WIDTH)}"),
        Span(" ${listOfNotNull(device, event.owner, event.detail).joinToString("  ")}", Style.MUTED),
    )

    private fun frame(canvas: Canvas, x: Int, y: Int, width: Int, height: Int, title: String, focused: Boolean) =
        canvas.frame(x, y, width, height, listOf(Span(title, Style.BOLD)), style = if (focused) Style.BOLD else Style.MUTED, strong = focused)

    private fun centered(canvas: Canvas, x: Int, y: Int, width: Int, text: String) {
        canvas.put(x + 2, y + 1, text, Style.MUTED, width - 4)
    }

    private companion object {
        val clockTime: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        const val LEAST_HEIGHT = 4
        const val MOST_HEIGHT = 60
        const val LEAST_CARDS = 10
        const val LEAST_WIDTH = 34
        const val TICKET_PAGE = 3
        const val EVENT_WIDTH = 14
    }
}
