package dawr.tui

/** The colors that every terminal has. The person chose how they look, so they fit a light and a dark background. */
internal enum class Color(val code: Int) { FREE(32), AGENT(94), PERSON(33), WARNING(31) }

internal data class Style(val color: Color? = null, val bold: Boolean = false, val dim: Boolean = false, val reverse: Boolean = false) {
    /** Starts this style, whatever was there before. */
    fun code(colors: Boolean) =
        listOfNotNull(0, 1.takeIf { bold }, 2.takeIf { dim }, 7.takeIf { reverse }, color?.code?.takeIf { colors }).joinToString(";", "\u001b[", "m")

    companion object {
        val PLAIN = Style()
        val BOLD = Style(bold = true)
        val MUTED = Style(dim = true)
    }
}

internal data class Span(val text: String, val style: Style = Style.PLAIN)

/** What the terminal shows: one character in each cell. After a wide one there is an empty cell. */
internal class Canvas(val width: Int, val height: Int) {
    private data class Cell(val text: String, val style: Style)

    private val cells = Array(height) { Array(width) { BLANK } }

    /** Draws the [line] in [room] cells at most, and returns the column after it. Outside of the canvas nothing happens. */
    fun put(x: Int, y: Int, line: List<Span>, room: Int = width - x): Int {
        val end = minOf(x + room, width)
        var column = x
        for ((index, span) in line.withIndex()) {
            val left = end - column
            val more = line.drop(index + 1).any { it.text.isNotEmpty() }
            val fits = widthOfText(span.text) <= if (more) left - 1 else left
            for (cluster in clusters(if (fits) span.text else shorten(span.text, left))) {
                val cell = Cell(cluster.text, span.style)
                if (cluster.width == 2) setWide(column, y, cell) else set(column, y, cell)
                column += cluster.width
            }
            if (!fits) break
        }
        return column
    }

    fun put(x: Int, y: Int, text: String, style: Style = Style.PLAIN, room: Int = width - x) = put(x, y, listOf(Span(text, style)), room)

    /** Clears a part and draws a frame around it, with a [title] on the left and one on the right. A [strong] frame stands out without colors. */
    fun frame(x: Int, y: Int, width: Int, height: Int, title: List<Span>, right: List<Span> = emptyList(), style: Style = Style.MUTED, strong: Boolean = false) {
        val (sides, corners) = if (strong) "\u2501\u2503" to "\u250F\u2513\u2517\u251B" else "\u2500\u2502" to "\u256D\u256E\u2570\u256F"
        for (row in 0 until height) {
            val first = row == 0
            val edge = first || row == height - 1
            val (from, to) = if (first) corners[0] to corners[1] else if (edge) corners[2] to corners[3] else sides[1] to sides[1]
            set(x, y + row, Cell("$from", style))
            for (column in 1 until width - 1) set(x + column, y + row, if (edge) Cell("${sides[0]}", style) else BLANK)
            set(x + width - 1, y + row, Cell("$to", style))
        }
        val rightWidth = right.sumOf { widthOfText(it.text) }
        val room = width - 6 - if (rightWidth > 0) rightWidth + 3 else 0
        if (title.isNotEmpty() && room > 0) set(put(x + 2, y, listOf(Span(" ")) + title, room + 1), y, BLANK)
        if (rightWidth > 0) put(x + width - rightWidth - 4, y, listOf(Span(" ")) + right + Span(" "), rightWidth + 2)
    }

    /** Draws the rows of [other] from [top] on. It is as wide as this one. */
    fun copy(other: Canvas, top: Int, y: Int, rows: Int) {
        for (row in 0 until rows) if (y + row in 0 until height) (other.cells.getOrNull(top + row) ?: Array(width) { BLANK }).copyInto(cells[y + row])
    }

    /** Half of a wide character cannot stay, so a cell that replaces one half clears the other. */
    private fun set(x: Int, y: Int, cell: Cell) {
        if (y !in 0 until height || x !in 0 until width) return
        val row = cells[y]
        if (row[x].text.isEmpty()) row[x - 1] = BLANK
        if (row.getOrNull(x + 1)?.text?.isEmpty() == true) row[x + 1] = BLANK
        row[x] = cell
    }

    private fun setWide(x: Int, y: Int, cell: Cell) {
        if (y !in 0 until height || x < 0 || x + 1 >= width) return
        set(x, y, BLANK)
        set(x + 1, y, BLANK)
        cells[y][x] = cell
        cells[y][x + 1] = Cell("", cell.style)
    }

    /** What the terminal has to get, when it shows [before] now. Null stands for an unknown screen. */
    fun changes(before: Canvas?, colors: Boolean): String = buildString {
        val known = before?.takeIf { it.width == width && it.height == height }
        if (known == null) append("\u001b[0m\u001b[2J")
        for (y in 0 until height) {
            val row = cells[y]
            val old = known?.cells?.get(y)
            if (old != null && row.contentEquals(old)) continue
            // Terminals do not agree on the width of rare characters, so a row with one is drawn as a whole.
            val whole = old == null || (row + old).any { !it.isCommon() }
            if (whole && old != null) append(at(0, y)).append("\u001b[0m\u001b[2K")
            append(if (whole) row(row, y, colors) { row[it] != BLANK } else row(row, y, colors) { row[it] != old[it] })
        }
    }

    private fun row(row: Array<Cell>, y: Int, colors: Boolean, wanted: (Int) -> Boolean) = buildString {
        var cursor = -1
        var style: Style? = null
        for (x in row.indices) {
            val cell = row[x]
            if (!wanted(x) || cell.text.isEmpty()) continue
            if (cursor != x) append(at(x, y))
            if (style != cell.style) append(cell.style.code(colors))
            style = cell.style
            append(cell.text)
            cursor = if (cell.isCommon()) x + 1 else -1
        }
        if (style != null) append("\u001b[0m")
    }

    private fun Cell.isCommon() = text.length == 1 && (text[0] < '\u0250' || text[0] in '\u2010'..'\u25FF')

    private fun at(x: Int, y: Int) = "\u001b[${y + 1};${x + 1}H"

    /** The text alone, for tests. */
    override fun toString() = cells.joinToString("\n") { row -> row.joinToString("") { it.text }.trimEnd() }

    fun styleAt(x: Int, y: Int) = cells[y][x].style

    private companion object {
        val BLANK = Cell(" ", Style.PLAIN)
    }
}
