package dawr.tui

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Does what a terminal does with the output, as far as Dawr uses it. */
private class FakeTerminal(val width: Int, val height: Int) {
    private val cells = Array(height) { Array(width) { " " } }
    private var x = 0
    private var y = 0

    fun write(output: String) {
        var rest = output
        while (rest.isNotEmpty()) {
            val code = Regex("^\u001b\\[([0-9;]*)([A-Za-z])").find(rest)
            if (code == null) {
                val cluster = clusters(rest.substringBefore('\u001b')).first()
                cells[y][x] = cluster.text
                if (cluster.width == 2) cells[y][x + 1] = ""
                x += cluster.width
                rest = rest.drop(cluster.text.length)
                continue
            }
            val (numbers, kind) = code.destructured
            when (kind) {
                "H" -> numbers.split(";").map { it.toInt() - 1 }.let { (row, column) -> y = row; x = column }
                "J" -> cells.forEach { it.fill(" ") }
                "K" -> cells[y].fill(" ")
                "m" -> Unit
                else -> error("unknown code $kind")
            }
            rest = rest.drop(code.value.length)
        }
    }

    override fun toString() = cells.joinToString("\n") { it.joinToString("").trimEnd() }
}

class CanvasTest {
    @Test
    fun `the terminal shows the canvas after every change`() {
        val random = Random(7)
        val texts = listOf("Pixel 8", "\u624B\u673A", "e\u0301clair", "\uD83D\uDCF1 phone", "\u001b[2J", "\u0647\u0627\u062A\u0641", " ", "In use")
        val terminal = FakeTerminal(30, 8)
        var shown: Canvas? = null
        repeat(500) { round ->
            val next = Canvas(30, 8)
            if (random.nextBoolean()) next.frame(random.nextInt(-3, 20), random.nextInt(-3, 6), random.nextInt(8, 25), random.nextInt(2, 7), listOf(Span("title")), listOf(Span("Free")))
            repeat(random.nextInt(8)) { next.put(random.nextInt(-4, 32), random.nextInt(-1, 9), texts.random(random), Style(Color.entries.random(random)), random.nextInt(0, 20)) }

            terminal.write(next.changes(shown, colors = true))

            assertEquals("$next", "$terminal", "round $round")
            shown = next
        }
    }

    @Test
    fun `only what changed is sent`() {
        fun canvas(state: String) = Canvas(40, 5).apply { put(2, 1, "Pixel"); put(10, 1, state) }

        assertEquals("", canvas("Free").changes(canvas("Free"), colors = true))
        assertEquals("\u001b[2;11H\u001b[0mBusy\u001b[0m", canvas("Busy").changes(canvas("Free"), colors = true))
        assertTrue(canvas("Free").changes(Canvas(39, 5), colors = true).startsWith("\u001b[0m\u001b[2J"))
    }

    @Test
    fun `without colors the rest of the style stays`() {
        val canvas = Canvas(10, 1).apply { put(0, 0, "Free", Style(Color.FREE, bold = true)) }

        assertContains(canvas.changes(null, colors = true), "\u001b[0;1;32mFree")
        assertContains(canvas.changes(null, colors = false), "\u001b[0;1mFree")
        assertFalse("32" in canvas.changes(null, colors = false))
    }

    @Test
    fun `a line ends with dots where the room ends`() {
        val canvas = Canvas(20, 4)
        canvas.put(0, 0, listOf(Span("agent-1"), Span("  login tests of the app")), 12)
        canvas.frame(0, 1, 20, 3, listOf(Span("A phone with a long name")), listOf(Span("Free")))

        assertEquals("agent-1  lo\u2026\n\u256D\u2500 A phon\u2026 \u2500 Free \u2500\u256E\n\u2502                  \u2502\n\u2570${"\u2500".repeat(18)}\u256F", "$canvas")
        assertEquals("\u250F\u2501 A lon\u2026 \u2501\u2513", "${Canvas(12, 2).apply { frame(0, 0, 12, 2, listOf(Span("A long name")), strong = true) }}".lines().first())
    }
}
