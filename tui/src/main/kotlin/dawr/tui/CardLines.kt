package dawr.tui

import dawr.core.Card
import dawr.core.DeviceState
import dawr.desk.CardAction
import dawr.desk.actions
import dawr.desk.describe
import dawr.desk.isFree
import dawr.desk.runsLong
import dawr.desk.stateText
import dawr.desk.timeText
import dawr.desk.underWay

/** The key of each action. It is a letter of its name, and none of those that move or open something. */
internal val CardAction.key: Char
    get() = when (this) {
        CardAction.CLAIM -> 'c'
        CardAction.OUT_OF_SERVICE -> 's'
        CardAction.RESTORE -> 'e'
        CardAction.GIVE_BACK -> 'g'
        CardAction.DECLINE -> 'd'
        CardAction.QUEUE -> 'u'
        CardAction.RELEASE -> 'r'
        CardAction.REVOKE -> 'v'
        CardAction.TAKE_OVER -> 't'
    }

/** A card of the board with what the person has started on it. */
internal class ShownCard(val card: Card, waiting: Boolean, claiming: Boolean) {
    val actions = card.actions(waiting, claiming)
    private val underWay = card.underWay(waiting, claiming)

    val color = when {
        card.lease?.ofPerson == true -> Color.PERSON
        card.lease != null -> Color.AGENT
        card.isFree -> Color.FREE
        else -> null
    }

    val state = Span("\u25CF ${card.stateText()}", if (color == null) Style.MUTED else Style(color))

    /** What stands in the frame of the card. The actions come last. */
    fun lines(width: Int, now: Long): List<List<Span>> = listOf(listOf(Span(card.device.describe(), Style.MUTED))) + holder(width, now) + buttons(width)

    private fun holder(width: Int, now: Long): List<List<Span>> = buildList {
        val lease = card.lease ?: return@buildList
        if (!lease.ofPerson) add(listOfNotNull(Span(lease.owner, Style.BOLD), lease.purpose?.let { Span("  $it") }))
        val long = card.runsLong(now)
        val time = card.timeText(now) + if (long) ", longer than usual" else ""
        wrap(time, width, 2).forEach { add(listOf(Span(it, if (long) WARNING else Style.MUTED))) }
        val state = card.device.state
        if (state != DeviceState.ONLINE) add(listOf(Span("The device is ${state.id}.", if (state == DeviceState.SHUTDOWN) Style.MUTED else WARNING)))
        card.request?.takeIf { lease.ofPerson }?.let { request ->
            wrap("${request.owner} asks: ${request.reason}", width, 3).forEach { add(listOf(Span(it, Style.BOLD))) }
        }
        card.lastCommand?.let { command -> wrap("$ $command", width, 2).forEach { add(listOf(Span(it))) } }
    }

    /** As many lines as they need. */
    private fun buttons(width: Int): List<List<Span>> {
        val parts = listOfNotNull(underWay?.let { listOf(Span(it, Style(Color.PERSON))) }) + actions.map { button(it.key, it.label) }
        return flow(parts, width)
    }
}

internal val WARNING = Style(Color.WARNING)

internal fun button(key: Char, label: String) = listOf(Span("$key", Style(bold = true, reverse = true)), Span(" $label"))

/** Puts the [parts] next to each other, and starts a new line when one does not fit any more. */
internal fun flow(parts: List<List<Span>>, width: Int): List<List<Span>> {
    val lines = mutableListOf<List<Span>>()
    var used = 0
    for (part in parts) {
        val length = part.sumOf { widthOfText(it.text) }
        if (lines.isEmpty() || used + GAP.length + length > width) {
            lines += part
            used = length
        } else {
            lines[lines.lastIndex] = lines.last() + Span(GAP) + part
            used += GAP.length + length
        }
    }
    return lines
}

private const val GAP = "  "
