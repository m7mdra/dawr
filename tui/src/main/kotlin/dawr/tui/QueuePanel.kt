package dawr.tui

import dawr.core.Board
import dawr.core.Ticket
import dawr.core.duration
import dawr.desk.describe

/** Who waits for a device. A ticket can be selected on the full screen only. */
internal class QueuePanel {
    private var board = Board(emptyList(), emptyList(), emptyList())

    /** The selection stays on its ticket when others come and go. */
    private var ticket: Long? = null
    private var row = 0

    /** Null when nobody waits. */
    val selected: Ticket? get() = board.queue.getOrNull(row)
    val selectedIsFirst get() = row == 0

    fun arrange(board: Board) {
        this.board = board
        val found = board.queue.indexOfFirst { it.id == ticket }
        select(if (found >= 0) found else row)
    }

    private fun select(wanted: Int) {
        row = wanted.coerceIn(0, board.queue.lastIndex.coerceAtLeast(0))
        ticket = selected?.id
    }

    /** Returns false for a key that does not move. */
    fun move(key: Key): Boolean {
        when (key) {
            Key.Named.UP -> select(row - 1)
            Key.Named.DOWN -> select(row + 1)
            Key.Named.PAGE_UP -> select(row - PAGE)
            Key.Named.PAGE_DOWN -> select(row + PAGE)
            Key.Named.HOME -> select(0)
            Key.Named.END -> select(board.queue.lastIndex)
            else -> return false
        }
        return true
    }

    fun draw(canvas: Canvas, area: Area, now: Long, focused: Boolean) {
        area.frame(canvas, "Queue", focused)
        area.fill(canvas, board.queue.flatMap { listOf(listOf(owner(it)), wish(it, now)) }.ifEmpty { NOBODY })
    }

    fun drawFull(canvas: Canvas, area: Area, now: Long) {
        area.frame(canvas, "Queue", focused = true)
        val tickets = board.queue.mapIndexed { index, ticket -> lines(ticket, now, area.columns, index == row) }
        if (tickets.isEmpty()) return area.fill(canvas, NOBODY)
        var first = row
        var used = tickets[row].size
        while (first > 0 && used + tickets[first - 1].size <= area.rows) used += tickets[--first].size
        area.fill(canvas, tickets.drop(first).flatten())
    }

    private fun lines(ticket: Ticket, now: Long, width: Int, isSelected: Boolean): List<List<Span>> {
        val purpose = ticket.purpose?.let { wrap(it, width - 2, PURPOSE_LINES) }.orEmpty().map { listOf(Span(it)) }
        val lines = listOf(listOf(owner(ticket))) + purpose + listOf(wish(ticket, now))
        return lines.mapIndexed { index, line -> listOf(Span(if (isSelected && index == 0) "\u203A " else "  ", Style.BOLD)) + line } + listOf(emptyList())
    }

    private fun owner(ticket: Ticket): Span {
        val ofPerson = ticket.ownerKind == "human"
        return Span(if (ofPerson) "You" else ticket.owner, Style(Color.PERSON.takeIf { ofPerson }, bold = true))
    }

    private fun wish(ticket: Ticket, now: Long) = listOf(Span("${board.describe(ticket.wants)}, waiting ${duration(now - ticket.createdAt)}", Style.MUTED))

    private companion object {
        val NOBODY = listOf(listOf(Span("Nobody waits for a device.", Style.MUTED)))
        const val PAGE = 3
        const val PURPOSE_LINES = 3
    }
}
