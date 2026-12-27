package dawr.tui

import dawr.core.Board
import dawr.core.Card
import dawr.core.Ticket
import dawr.desk.Action
import dawr.desk.CardAction
import dawr.desk.DeskState
import dawr.desk.Option
import dawr.desk.Release
import dawr.desk.asked
import dawr.desk.claimLengths
import dawr.desk.noByClosing
import dawr.desk.notice
import dawr.desk.perform
import dawr.desk.question
import dawr.desk.summary
import java.time.ZoneId

internal enum class Focus { CARDS, QUEUE, EVENTS }

/** Everything on the screen. It gets the state of the desk and the keys, and knows nothing of the terminal. [clock] is in milliseconds. */
internal class Ui(private val clock: () -> Long, private val perform: (Action) -> Unit, private val options: () -> List<Option> = { emptyList() }, zone: ZoneId = ZoneId.systemDefault()) {
    private var state = DeskState()
    private var release: Release? = null
    private val cards = Cards()
    private val panels = Panels(zone)
    private var focus = Focus.CARDS

    /** The queue or the events fill the screen. */
    private var isFull = false
    private var box: Box? = null
    private var width = 80
    private var height = 24

    private var message: String? = null
    private var messageEnds = 0L

    /** Before this moment, a key that acts on something was meant for what was on the screen before. */
    private var quietUntil = 0L
    private var pasting = false

    /** The ticket whose request the person has just answered. The board still shows it for a moment. */
    private var answered: Long? = null
    private var answeredAt = 0L
    private var rungFor: Long? = null

    var wantsToQuit = false
        private set

    private var bell = false

    /** How many events the screen can show. */
    val wantedEvents get() = panels.events.wanted

    fun say(text: String) {
        message = text
        messageEnds = clock() + MESSAGE_MS
    }

    /** The person should hear this, because they may look somewhere else. */
    fun ring() {
        bell = true
    }

    /** True once after [ring]. */
    fun takeBell() = bell.also { bell = false }

    fun show(release: Release?) {
        this.release = release
    }

    /** Some terminals say 0 when they do not know their size. */
    fun resize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        this.width = width
        this.height = height
        arrange()
    }

    fun show(state: DeskState) {
        val before = subject()
        this.state = state
        arrange()
        if (box == null && subject() != before) ignoreKeysFor(CHANGE_MS)
        val board = state.board ?: return
        box?.takeUnless { it.fits(board) }?.let { box = if (it is RequestBox && !it.takesText) null else Notice(it.title, "This is over. The device has changed in the meantime.") }
        showRequest(board)
    }

    /** What a letter acts on. */
    private fun subject(): Any? = when {
        focus == Focus.CARDS -> cards.selected?.card?.let { it.device.id to it.lease?.id }
        isFull && focus == Focus.QUEUE -> panels.queue.selected?.id
        else -> null
    }

    private fun arrange() {
        val board = state.board ?: return
        cards.arrange(board, state.claiming, width)
        panels.arrange(board)
    }

    /** The box of a request waits until another one is closed, because the person may be typing. */
    private fun showRequest(board: Board) {
        val card = board.asked() ?: return
        val request = card.request ?: return
        if (request.ticketId == answered && clock() - answeredAt < ANSWER_MS) return
        if (request.ticketId != rungFor) {
            rungFor = request.ticketId
            ring()
            if (box != null) say("${request.owner} asks for ${card.device.name}. Close this box to answer.")
        }
        if (box != null) return
        fun answer(action: Action) {
            answered = request.ticketId
            answeredAt = clock()
            perform(action)
        }
        box = RequestBox(card, request, yes = { answer(card.perform(CardAction.GIVE_BACK)) }, no = { text -> answer(text?.let { card.perform(CardAction.DECLINE, it) } ?: card.noByClosing()) })
        ignoreKeysFor(REQUEST_MS)
    }

    private fun ignoreKeysFor(millis: Long) {
        quietUntil = clock() + millis
    }

    fun press(key: Key) {
        when {
            key == Key.Named.QUIT -> wantsToQuit = true
            key == Key.Named.PASTE_START -> pasting = true
            key == Key.Named.PASTE_END -> pasting = false
            pasting -> paste(key)
            else -> {
                val open = box
                if (open == null) pressOnScreen(key) else if (!isQuiet()) box = open.press(key)
                if (box == null) state.board?.let(::showRequest)
            }
        }
    }

    private fun isQuiet() = clock() < quietUntil

    private fun paste(key: Key) {
        val open = box?.takeIf { it.takesText } ?: return
        if (key is Key.Typed) open.press(key) else if (key == Key.Named.ENTER) open.press(Key.Typed(" "))
    }

    private fun pressOnScreen(key: Key) {
        val direction = if (key is Key.Typed) letters[key.text.lowercase()] ?: key else key
        when {
            key.isKey('q') -> wantsToQuit = true
            key.isKey('?') -> box = Help
            key.isKey('o') -> box = Menu("Options", options().mapIndexed { index, option -> Entry('1' + index, option.text, option.enabled) { null.also { option.choose() } } })
            isFull -> pressOnFull(key, direction)
            key.isKey('p') -> togglePanels()
            key.isKey('+') || key.isKey('=') -> panels.grow(1)
            key.isKey('-') -> panels.grow(-1)
            key == Key.Named.TAB -> turnFocus(1)
            key == Key.Named.BACK_TAB -> turnFocus(-1)
            key == Key.Named.ESCAPE -> focus = Focus.CARDS
            focus != Focus.CARDS -> pressOnPanel(direction)
            direction == Key.Named.DOWN && cards.isInLastRow && panels.shown -> focus = Focus.QUEUE
            else -> cards.move(direction) || isQuiet() || pressOnCard(key)
        }
    }

    private fun pressOnPanel(key: Key) {
        when (key) {
            Key.Named.ENTER -> isFull = true
            Key.Named.UP -> focus = Focus.CARDS
            Key.Named.LEFT -> focus = Focus.QUEUE
            Key.Named.RIGHT -> focus = Focus.EVENTS
            else -> Unit
        }
    }

    private fun pressOnFull(key: Key, direction: Key) {
        when {
            key == Key.Named.ESCAPE -> {
                isFull = false
                panels.events.reset()
            }
            key == Key.Named.TAB || key == Key.Named.BACK_TAB -> focus = if (focus == Focus.QUEUE) Focus.EVENTS else Focus.QUEUE
            focus == Focus.EVENTS -> panels.events.move(direction)
            else -> panels.queue.move(direction) || isQuiet() || pressOnTicket(key)
        }
    }

    private fun togglePanels() {
        panels.shown = !panels.shown
        if (!panels.shown) focus = Focus.CARDS
    }

    private fun turnFocus(step: Int) {
        panels.shown = true
        focus = Focus.entries[(focus.ordinal + step).mod(Focus.entries.size)]
    }

    private fun pressOnCard(key: Key): Boolean {
        val shown = cards.selected ?: return false
        val card = shown.card
        val entries = shown.actions.map { action -> Entry(action.key, action.label) { start(card, action) } }
        box = if (key == Key.Named.ENTER) {
            Menu(card.device.name, entries) { it.has(card) }
        } else {
            entries.firstOrNull { key.isKey(it.key) }?.choose()
        }
        return true
    }

    /** Runs the [action], or returns the box that asks for more. */
    private fun start(card: Card, action: CardAction): Box? {
        val question = card.question(action)
        return when {
            action == CardAction.CLAIM -> Menu("Claim ${card.device.name}", claimLengths.mapIndexed { index, (text, secs) ->
                Entry('1' + index, text) { null.also { perform(card.perform(action, lengthSecs = secs)) } }
            }) { it.has(card) }
            question != null -> QuestionBox(question, action.label, { it.has(card) }) { answer -> perform(card.perform(action, answer)) }
            else -> null.also { perform(card.perform(action)) }
        }
    }

    /** False when the device is gone, or when somebody else has it now or asks for it. */
    private fun Board.has(card: Card) = cards.any {
        it.device.id == card.device.id && it.lease?.id == card.lease?.id && it.lease?.ending == card.lease?.ending && it.request?.ticketId == card.request?.ticketId
    }

    private fun pressOnTicket(key: Key): Boolean {
        val ticket = panels.queue.selected ?: return false
        val entries = ticketEntries(ticket)
        box = if (key == Key.Named.ENTER) {
            Menu("Ticket of ${ticket.owner}", entries) { board -> board.queue.any { it.id == ticket.id } }
        } else {
            entries.firstOrNull { key.isKey(it.key) }?.choose()
        }
        return true
    }

    private fun ticketEntries(ticket: Ticket) = listOfNotNull(
        Entry('f', "Front") { null.also { perform(Action.Front(ticket.id)) } }.takeUnless { panels.queue.selectedIsFirst },
        Entry('c', "Cancel") { null.also { perform(Action.Cancel(ticket.id)) } },
    )

    fun draw(): Canvas {
        val canvas = Canvas(width, height)
        if (width < LEAST_WIDTH || height < LEAST_HEIGHT) return canvas.also { it.put(0, 0, "Make the terminal larger.") }
        val top = drawTop(canvas)
        val foot = footer()
        foot.forEachIndexed { index, line -> canvas.put(1, height - foot.size + index, line) }
        val room = height - top - foot.size
        val board = state.board
        if (board != null) drawBoard(canvas, board, top, room) else if (state.problem == null) canvas.put(1, top + 1, "Reading the ledger.", Style.MUTED)
        box?.let { drawBox(canvas, it) }
        return canvas
    }

    /** Returns the first line below it. */
    private fun drawTop(canvas: Canvas): Int {
        val update = release?.notice().orEmpty()
        canvas.put(1, 0, listOf(Span("Dawr", Style.BOLD), Span("  ${state.board?.summary().orEmpty()}", Style.MUTED)))
        if (update.isNotEmpty()) canvas.put(width - widthOfText(update) - 1, 0, update, Style(Color.PERSON))
        val problem = state.problem?.let { listOf(Span("Cannot read the ledger: $it. Dawr tries again every few seconds.", WARNING)) }
        val shown = state.warnings.take(if (state.warnings.size > MOST_WARNINGS) MOST_WARNINGS - 1 else MOST_WARNINGS).map { listOf(Span(it, Style.MUTED)) }
        val more = (state.warnings.size - shown.size).takeIf { it > 0 }?.let { listOf(Span("$it more warnings. `dawr list` prints them.", Style.MUTED)) }
        val lines = listOfNotNull(problem) + shown + listOfNotNull(more)
        lines.forEachIndexed { index, line -> canvas.put(1, 1 + index, line, width - 2) }
        return 1 + lines.size
    }

    private fun drawBoard(canvas: Canvas, board: Board, top: Int, room: Int) {
        if (isFull) return panels.drawFull(canvas, top, room, state.now, focus)
        val low = panels.height(room, focus != Focus.CARDS)
        if (board.cards.isEmpty()) {
            wrap("No devices yet. Connect a phone with USB debugging, or create an emulator or a simulator.", width - 2).forEachIndexed { index, line -> canvas.put(1, top + 1 + index, line, Style.MUTED) }
        } else {
            cards.draw(canvas, top, room - low, state.now, focus == Focus.CARDS)
        }
        if (low > 0) panels.draw(canvas, top + room - low, low, state.now, focus)
    }

    private fun footer(): List<List<Span>> {
        message?.takeIf { clock() < messageEnds }?.let { text -> return wrap(text, width - 2, 3).map { listOf(Span(it, Style.BOLD)) } }
        val everywhere = listOf(hint("o", "Options"), hint("?", "Keys"), hint("q", "Quit"))
        return flow((if (isFull) fullHints() else hints()) + everywhere, width - 2).take(2)
    }

    private fun hints() = listOf(
        hint("arrows", "Move"),
        hint("enter", if (focus == Focus.CARDS) "Actions" else "Full screen"),
        hint("tab", when (focus) { Focus.CARDS -> "Queue"; Focus.QUEUE -> "Events"; Focus.EVENTS -> "Devices" }),
        hint("p", if (panels.shown) "Hide panels" else "Show panels"),
    )

    private fun fullHints(): List<List<Span>> {
        val tickets = panels.queue.selected?.takeIf { focus == Focus.QUEUE }?.let(::ticketEntries).orEmpty()
        return listOf(hint("esc", "Back"), if (focus == Focus.QUEUE) hint("arrows", "Move") else hint("arrows, space", "Scroll")) +
            tickets.map { button(it.key, it.label) } + listOf(hint("tab", if (focus == Focus.QUEUE) "Events" else "Queue"))
    }

    private fun hint(key: String, text: String) = listOf(Span(key, Style.BOLD), Span(" $text", Style.MUTED))

    private fun drawBox(canvas: Canvas, box: Box) {
        val boxWidth = minOf(width - 2, BOX_WIDTH)
        val lines = box.lines(boxWidth - 4, height - 2)
        val boxHeight = minOf(lines.size + 2, height)
        val x = (width - boxWidth) / 2
        val y = (height - boxHeight) / 2
        canvas.frame(x, y, boxWidth, boxHeight, listOf(Span(box.title, Style.BOLD)), style = Style(if (box is RequestBox) Color.PERSON else null, bold = true), strong = true)
        lines.take(boxHeight - 2).forEachIndexed { index, line -> canvas.put(x + 2, y + 1 + index, line, boxWidth - 4) }
    }

    private companion object {
        val letters = mapOf("h" to Key.Named.LEFT, "j" to Key.Named.DOWN, "k" to Key.Named.UP, "l" to Key.Named.RIGHT, " " to Key.Named.PAGE_DOWN, "b" to Key.Named.PAGE_UP)
        const val MESSAGE_MS = 8_000L
        const val CHANGE_MS = 700L
        const val REQUEST_MS = 1_000L
        const val ANSWER_MS = 5_000L
        const val LEAST_WIDTH = 30
        const val LEAST_HEIGHT = 8
        const val BOX_WIDTH = 66
        const val MOST_WARNINGS = 3
    }
}
