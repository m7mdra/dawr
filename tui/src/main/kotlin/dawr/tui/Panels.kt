package dawr.tui

import dawr.core.Board
import java.time.ZoneId

/** The queue and the events below the cards. They show the start of each. */
internal class Panels(zone: ZoneId) {
    val queue = QueuePanel()
    val events = EventsPanel(zone)
    var shown = true
    private var wantedHeight = 10

    fun arrange(board: Board) {
        queue.arrange(board)
        events.arrange(board)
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

    fun draw(canvas: Canvas, y: Int, height: Int, now: Long, focus: Focus) {
        val queueWidth = (canvas.width * 2 / 5).coerceAtLeast(minOf(LEAST_WIDTH, canvas.width / 2))
        queue.draw(canvas, Area(0, y, queueWidth, height), now, focus == Focus.QUEUE)
        events.draw(canvas, Area(queueWidth + 1, y, canvas.width - queueWidth - 1, height), focus == Focus.EVENTS)
    }

    /** The panel that has the [focus] alone, on all of the [height]. */
    fun drawFull(canvas: Canvas, y: Int, height: Int, now: Long, focus: Focus) {
        val area = Area(0, y, canvas.width, height)
        if (focus == Focus.QUEUE) queue.drawFull(canvas, area, now) else events.drawFull(canvas, area)
    }

    private companion object {
        const val LEAST_HEIGHT = 4
        const val MOST_HEIGHT = 60
        const val LEAST_CARDS = 10
        const val LEAST_WIDTH = 34
    }
}

/** A part of the screen with a frame. */
internal class Area(val x: Int, val y: Int, val width: Int, val height: Int) {
    val rows get() = (height - 2).coerceAtLeast(1)
    val columns get() = width - 4

    fun frame(canvas: Canvas, title: String, focused: Boolean, right: String = "") = canvas.frame(
        x, y, width, height, listOf(Span(title, Style.BOLD)), listOf(Span(right, Style.MUTED)).filter { right.isNotEmpty() },
        style = if (focused) Style.BOLD else Style.MUTED, strong = focused,
    )

    /** Writes the lines that fit. */
    fun fill(canvas: Canvas, lines: List<List<Span>>) =
        lines.take(height - 2).forEachIndexed { index, line -> canvas.put(x + 2, y + 1 + index, line, columns) }
}
