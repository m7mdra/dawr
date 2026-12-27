package dawr.tui

import dawr.core.Board
import dawr.desk.Section
import dawr.desk.personWaitsFor
import dawr.desk.sections

/** The cards in rows, and the one that is selected. */
internal class Cards {
    private class Row(val section: Section?, val cards: List<ShownCard>)

    private var rows = emptyList<List<ShownCard>>()
    private var sections = emptyList<Pair<Section, List<List<ShownCard>>>>()
    private var columns = 1

    /** The selection stays on its device when the cards change places. */
    private var device: String? = null
    private var index = 0
    private var top = 0

    private val all get() = rows.flatten()

    /** Null when there is no device. */
    val selected get() = all.getOrNull(index)

    /** Has to run before a key moves the selection, because the width decides what is above and below. */
    fun arrange(board: Board, claiming: Set<String>, width: Int) {
        columns = (width / LEAST_WIDTH).coerceAtLeast(1)
        sections = board.sections().map { section ->
            section to section.cards.map { ShownCard(it, board.personWaitsFor(it), it.device.id in claiming) }.chunked(columns)
        }
        rows = sections.flatMap { it.second }
        val found = all.indexOfFirst { it.card.device.id == device }
        select(if (found >= 0) found else index)
    }

    val isInLastRow get() = rows.isEmpty() || index >= start(rows.lastIndex)

    private fun select(wanted: Int) {
        index = wanted.coerceIn(0, all.lastIndex.coerceAtLeast(0))
        device = selected?.card?.device?.id
    }

    /** Returns false for a key that does not move. */
    fun move(key: Key): Boolean {
        when (key) {
            Key.Named.LEFT -> select(index - 1)
            Key.Named.RIGHT -> select(index + 1)
            Key.Named.UP -> moveRows(-1)
            Key.Named.DOWN -> moveRows(1)
            Key.Named.PAGE_UP -> moveRows(-PAGE)
            Key.Named.PAGE_DOWN -> moveRows(PAGE)
            Key.Named.HOME -> select(0)
            Key.Named.END -> select(all.lastIndex)
            else -> return false
        }
        return true
    }

    private fun moveRows(steps: Int) {
        if (rows.isEmpty()) return
        val row = rows.indices.last { start(it) <= index }
        val column = index - start(row)
        val target = (row + steps).coerceIn(rows.indices)
        if (target != row) select(start(target) + column.coerceAtMost(rows[target].lastIndex))
    }

    private fun start(row: Int) = rows.take(row).sumOf { it.size }

    /** Draws as many rows as fit, with the selected card among them. */
    fun draw(canvas: Canvas, y: Int, height: Int, now: Long, focused: Boolean) {
        val gaps = columns - 1
        val cardWidth = (canvas.width - gaps) / columns
        val lines = rows.map { row -> row.map { it.lines(cardWidth - 4, now) } }
        val heights = lines.map { row -> row.maxOf { it.size } + 2 }
        val everything = Canvas(canvas.width, heights.sum() + sections.size * 2)
        var line = 0
        var number = 0
        var visible = 0..0
        for ((section, sectionRows) in sections) {
            if (line > 0) line++
            val title = line
            everything.put(1, line++, listOf(Span(section.title, Style.BOLD), Span("  ${section.summary()}", Style.MUTED)))
            for ((position, row) in sectionRows.withIndex()) {
                val rowHeight = heights[number]
                row.forEachIndexed { column, shown ->
                    val isSelected = shown === selected
                    if (isSelected) visible = (if (position == 0) title else line)..<(line + rowHeight)
                    drawCard(everything, column * (cardWidth + 1), line, cardWidth, rowHeight, shown, lines[number][column], isSelected && focused)
                }
                line += rowHeight
                number++
            }
        }
        // The first line of the card matters most when the screen is too low for all of it.
        top = top.coerceAtLeast(visible.last + 1 - height).coerceAtMost(visible.first).coerceAtMost((line - height).coerceAtLeast(0)).coerceAtLeast(0)
        canvas.copy(everything, top, y, height)
        if (top > 0) canvas.put(canvas.width - MORE_ABOVE.length, y, MORE_ABOVE, Style.MUTED)
        if (top + height < line) canvas.put(canvas.width - MORE_BELOW.length, y + height - 1, MORE_BELOW, Style.MUTED)
    }

    private fun drawCard(canvas: Canvas, x: Int, y: Int, width: Int, height: Int, shown: ShownCard, lines: List<List<Span>>, selected: Boolean) {
        val frame = if (selected) Style(shown.color, bold = true) else Style.MUTED
        canvas.frame(x, y, width, height, listOf(Span(shown.card.device.name, Style.BOLD)), listOf(shown.state), frame, strong = selected)
        lines.forEachIndexed { index, line -> canvas.put(x + 2, y + 1 + index, line, width - 4) }
    }

    private companion object {
        /** One column on a terminal of the usual 80 characters. */
        const val LEAST_WIDTH = 46
        const val PAGE = 3
        const val MORE_ABOVE = " \u2191 more "
        const val MORE_BELOW = " \u2193 more "
    }
}
