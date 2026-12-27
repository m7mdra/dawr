package dawr.tui

import dawr.core.Board
import dawr.core.Card
import dawr.core.MAX_REQUEST_TEXT
import dawr.core.Request
import dawr.desk.Question

/** A box above the cards. It gets every key until it closes. */
internal abstract class Box(val title: String) {
    /** What stands in the frame, in about [height] lines. */
    abstract fun lines(width: Int, height: Int): List<List<Span>>

    /** Returns the box that is open after this [key]. Null closes it. */
    abstract fun press(key: Key): Box?

    /** A text field takes what is pasted. Everywhere else it could start something. */
    open val takesText = false

    /** False when the box is about something that is over. */
    open fun fits(board: Board) = true
}

internal class Entry(val key: Char, val label: String, val enabled: Boolean = true, val choose: () -> Box?)

internal class Menu(title: String, private val entries: List<Entry>, private val stillFits: (Board) -> Boolean = { true }) : Box(title) {
    private var index = entries.indexOfFirst { it.enabled }

    override fun lines(width: Int, height: Int) = entries.mapIndexed { row, entry -> entryLine(entry, row == index) } +
        listOf(emptyList(), hints("enter" to "Choose", "esc" to "Close"))

    override fun press(key: Key): Box? {
        when (key) {
            Key.Named.UP -> index = next(entries, index, -1)
            Key.Named.DOWN -> index = next(entries, index, 1)
            Key.Named.ENTER -> return entries.getOrNull(index)?.choose()
            Key.Named.ESCAPE -> return null
            is Key.Typed -> {
                val entry = entries.firstOrNull { it.enabled && key.isKey(it.key) }
                if (entry != null) return entry.choose()
                if (key.isKey('q')) return null
            }
            else -> Unit
        }
        return this
    }

    override fun fits(board: Board) = stillFits(board)
}

private fun entryLine(entry: Entry, selected: Boolean) = when {
    !entry.enabled -> listOf(Span("    ${entry.label}", Style.MUTED))
    else -> listOf(Span(if (selected) "\u203A " else "  ", Style.BOLD), Span("${entry.key}", Style(bold = true, reverse = selected)), Span(" ${entry.label}", if (selected) Style.BOLD else Style.PLAIN))
}

private fun next(entries: List<Entry>, from: Int, step: Int): Int =
    generateSequence(from + step) { it + step }.takeWhile { it in entries.indices }.firstOrNull { entries[it].enabled } ?: from.coerceAtLeast(if (step > 0) -1 else 0)

/** One line that a person types. */
private class TextField(private val label: String) {
    private var text = ""
    val answer get() = text.trim()

    fun press(key: Key) {
        text = when (key) {
            is Key.Typed -> (text + key.text).take(MAX_REQUEST_TEXT)
            Key.Named.BACKSPACE -> text.dropLast(clusters(text).lastOrNull()?.text?.length ?: 0)
            Key.Named.CLEAR -> ""
            else -> text
        }
    }

    fun lines(width: Int) = listOf(listOf(Span("$label:", Style.MUTED)), listOf(Span("> ", Style.BOLD), Span(endOf(text, width - 3)), Span(" ", Style(reverse = true))))
}

/** Asks for a reason. */
internal class QuestionBox(
    private val question: Question,
    private val confirm: String,
    private val stillFits: (Board) -> Boolean,
    private val onAnswer: (String?) -> Unit,
) : Box(question.title) {
    private val field = TextField(question.field)
    private val mayAnswer get() = !question.required || field.answer.isNotEmpty()

    override val takesText get() = true

    override fun lines(width: Int, height: Int) = text(question.text, width, height - FIELD_LINES) + field.lines(width) +
        listOf(emptyList(), if (mayAnswer) hints("enter" to confirm, "esc" to "Cancel") else hints("esc" to "Cancel"))

    override fun press(key: Key): Box? = when (key) {
        Key.Named.ESCAPE -> null
        Key.Named.ENTER -> if (mayAnswer) null.also { onAnswer(field.answer.ifEmpty { null }) } else this
        else -> also { field.press(key) }
    }

    override fun fits(board: Board) = stillFits(board)
}

/** An agent asks for the device of the person. The answer is yes or no, and closing the box is a no. */
internal class RequestBox(card: Card, val request: Request, private val yes: () -> Unit, private val no: (String?) -> Unit) : Box("${request.owner} asks for ${card.device.name}") {
    private val entries = listOf(
        Entry('y', "Yes, give it back") { null.also { yes() } },
        Entry('n', "No, with a message") { also { typing = true } },
    )

    /** Nothing is selected at first, so an Enter that was meant for something else is no answer. */
    private var index = -1
    private var typing = false
    private val field = TextField("Message, which the agent sees")

    override val takesText get() = typing

    override fun lines(width: Int, height: Int) = text(request.reason, width, height - FIELD_LINES) + if (typing) {
        field.lines(width) + listOf(emptyList(), hints("enter" to "Decline", "esc" to "Decline without a message"))
    } else {
        entries.mapIndexed { row, entry -> entryLine(entry, row == index) } + listOf(emptyList(), hints("esc" to "No, without a message"))
    }

    override fun press(key: Key): Box? {
        if (key == Key.Named.ESCAPE) return null.also { no(null) }
        if (typing) return typed(key)
        when (key) {
            Key.Named.UP -> index = next(entries, index, -1)
            Key.Named.DOWN -> index = next(entries, index, 1)
            Key.Named.ENTER -> return if (index < 0) this else entries[index].choose()
            is Key.Typed -> return entries.firstOrNull { key.isKey(it.key) }.let { if (it == null) this else it.choose() }
            else -> Unit
        }
        return this
    }

    private fun typed(key: Key): Box? {
        if (key != Key.Named.ENTER) return also { field.press(key) }
        return if (field.answer.isEmpty()) this else null.also { no(field.answer) }
    }

    override fun fits(board: Board) = board.cards.any { it.request?.ticketId == request.ticketId && it.request?.leaseId == request.leaseId }
}

/** Stays until the person has read it. What they were typing goes nowhere. */
internal class Notice(title: String, private val message: String) : Box(title) {
    override fun lines(width: Int, height: Int) = text(message, width, height - 2) + listOf(hints("enter" to "Close"))
    override fun press(key: Key): Box? = if (key == Key.Named.ENTER || key == Key.Named.ESCAPE) null else this
}

internal object Help : Box("Keys") {
    private val keys = listOf(
        "arrows, h j k l" to "Move between the cards, the queue and the events",
        "enter" to "Show what you can do with the card or the ticket, or open the queue or the events on the full screen",
        "a letter on a card" to "Do that at once",
        "tab" to "Go to the queue, the events and back",
        "space, b" to "One page down or up",
        "esc" to "Go back",
        "p" to "Hide or show the queue and the events",
        "+ and -" to "Change their height",
        "o" to "Options",
        "q" to "Quit",
    )

    override fun lines(width: Int, height: Int) = keys.flatMap { (key, text) ->
        wrap(text, (width - KEY_WIDTH).coerceAtLeast(10)).mapIndexed { row, line -> listOf(Span((if (row == 0) key else "").padEnd(KEY_WIDTH), Style.BOLD), Span(line)) }
    } + listOf(emptyList(), hints("esc" to "Close"))

    override fun press(key: Key): Box? = if (key is Key.Typed && !key.isKey('q') && !key.isKey('?') || key !is Key.Typed && key != Key.Named.ENTER && key != Key.Named.ESCAPE) this else null

    private const val KEY_WIDTH = 20
}

/** The lines below the text of a box: the field or the choices, and the keys. */
private const val FIELD_LINES = 5

private fun text(text: String, width: Int, height: Int): List<List<Span>> = wrap(text, width, height.coerceAtLeast(1)).map { listOf(Span(it)) } + listOf(emptyList())

internal fun hints(vararg keys: Pair<String, String>): List<Span> =
    keys.flatMapIndexed { index, (key, text) -> listOf(Span((if (index > 0) "   " else "") + key, Style.BOLD), Span(" $text", Style.MUTED)) }

internal fun Key.isKey(char: Char) = this is Key.Typed && text.lowercase() == "$char"
