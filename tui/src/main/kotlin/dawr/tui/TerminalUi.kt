package dawr.tui

import com.github.ajalt.mordant.input.RawModeScope
import com.github.ajalt.mordant.input.enterRawMode
import com.github.ajalt.mordant.rendering.AnsiLevel
import com.github.ajalt.mordant.terminal.Terminal
import dawr.core.LoginItem
import dawr.desk.CommandLink
import dawr.desk.Desk
import dawr.desk.Updates
import dawr.desk.options
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.FileDescriptor
import java.io.FileOutputStream
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds

/** The app in a terminal. */
class TerminalUi private constructor(private val terminal: Terminal) {
    private val colors = terminal.terminalInfo.ansiLevel != AnsiLevel.NONE

    /** Shows the [desk] until the person quits. Returns what to print after that: commands for them to run, and why their last actions did not work. */
    fun run(desk: Desk, loginItem: LoginItem?, commandLink: CommandLink?, updates: Updates): List<String> {
        val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val actions = mutableListOf<Job>()
        val afterwards = mutableListOf<String>()
        lateinit var ui: Ui
        ui = Ui(
            clock = ::now,
            perform = { action ->
                actions.removeAll { it.isCompleted }
                actions += background.launch { desk.perform(action) }
            },
            options = { options(loginItem, commandLink, updates, hand = { afterwards += it; "printed when you quit" }, say = ui::say) },
        )
        background.launch { desk.run { true } }
        background.launch { updates.run() }
        onScreen { screen, keys -> show(ui, desk, updates, screen, keys) }
        runBlocking { withTimeoutOrNull(LAST_ACTIONS_MS.milliseconds) { actions.joinAll() } }
        background.cancel()
        return afterwards + refusals(desk).map(::cleaned)
    }

    private fun refusals(desk: Desk) = generateSequence { desk.refusals.tryReceive().getOrNull() }.toList()

    private fun show(ui: Ui, desk: Desk, updates: Updates, screen: SecondScreen, keys: RawModeScope) {
        var shown: Canvas? = null
        while (!ui.wantsToQuit) {
            terminal.updateSize().let { ui.resize(it.width, it.height) }
            ui.show(updates.release.value)
            desk.eventLimit = ui.wantedEvents
            ui.show(desk.state.value)
            refusals(desk).forEach(ui::say)
            generateSequence { desk.news.tryReceive().getOrNull() }.forEach { ui.say("${it.title}. ${it.text}"); ui.ring() }
            val next = ui.draw()
            if (!screen.write(next.changes(shown, colors) + if (ui.takeBell()) "\u0007" else "")) return
            shown = next
            val key = keys.readKeyOrNull(KEY_WAIT_MS.milliseconds)?.toKey() ?: continue
            if (key == Key.Named.REDRAW) shown = null else ui.press(key)
        }
    }

    /** The terminal is as it was after this, also when the process is stopped. */
    private fun onScreen(block: (SecondScreen, RawModeScope) -> Unit) {
        val keys = terminal.enterRawMode()
        val screen = SecondScreen(FileOutputStream(FileDescriptor.out), ::now)
        fun restore() {
            screen.leave()
            runCatching { keys.close() }
        }
        // A terminal that takes no more output must not hold up the end.
        Runtime.getRuntime().addShutdownHook(thread(start = false) { thread(isDaemon = true) { restore() }.join(LEAVE_MS) })
        try {
            block(screen, keys)
        } finally {
            restore()
        }
    }

    private fun now() = System.nanoTime() / 1_000_000

    companion object {
        private const val KEY_WAIT_MS = 100
        private const val LAST_ACTIONS_MS = 5_000
        private const val LEAVE_MS = 1_000L

        /** Null when input or output is no terminal, or one that cannot move its cursor. */
        fun open(): TerminalUi? {
            val terminal = Terminal()
            val able = terminal.terminalInfo.interactive && System.getenv("TERM").orEmpty() !in listOf("", "dumb")
            return if (able) TerminalUi(terminal) else null
        }
    }
}
