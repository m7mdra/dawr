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
    private val output = FileOutputStream(FileDescriptor.out)
    private val colors = terminal.terminalInfo.ansiLevel != AnsiLevel.NONE

    /** Shows the [desk] until the person quits. Returns what they have to run in the terminal after that. */
    fun run(desk: Desk, loginItem: LoginItem?, commandLink: CommandLink?, updates: Updates): List<String> {
        val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val actions = mutableListOf<Job>()
        val afterwards = mutableListOf<String>()
        lateinit var ui: Ui
        ui = Ui(
            clock = { System.nanoTime() / 1_000_000 },
            perform = { action ->
                actions.removeAll { it.isCompleted }
                actions += background.launch { desk.perform(action) }
            },
            options = { options(loginItem, commandLink, updates, hand = { afterwards += it; "printed when you quit" }, say = ui::say) },
        )
        background.launch { desk.run { true } }
        background.launch { updates.run() }
        onScreen { keys -> show(ui, desk, updates, keys) }
        runBlocking { withTimeoutOrNull(LAST_ACTIONS_MS.milliseconds) { actions.joinAll() } }
        background.cancel()
        return afterwards
    }

    private fun show(ui: Ui, desk: Desk, updates: Updates, keys: RawModeScope) {
        var shown: Canvas? = null
        while (!ui.wantsToQuit) {
            terminal.updateSize().let { ui.resize(it.width, it.height) }
            ui.show(updates.release.value)
            ui.show(desk.state.value)
            generateSequence { desk.refusals.tryReceive().getOrNull() }.forEach(ui::say)
            generateSequence { desk.news.tryReceive().getOrNull() }.forEach { ui.say("${it.title}. ${it.text}"); ui.ring() }
            val next = ui.draw()
            write(next.changes(shown, colors) + if (ui.takeBell()) "\u0007" else "")
            shown = next
            val key = keys.readKeyOrNull(KEY_WAIT_MS.milliseconds)?.toKey() ?: continue
            if (key == Key.Named.REDRAW) shown = null else ui.press(key)
        }
    }

    /** Uses the second screen of the terminal, so what was there before comes back, also when this process is stopped. */
    private fun onScreen(block: (RawModeScope) -> Unit) {
        val keys = terminal.enterRawMode()
        var restored = false
        fun restore() {
            synchronized(output) {
                if (!restored) {
                    restored = true
                    runCatching { output.write(LEAVE.toByteArray()) }
                    runCatching { keys.close() }
                }
            }
        }
        Runtime.getRuntime().addShutdownHook(thread(start = false) { restore() })
        try {
            write(ENTER)
            block(keys)
        } finally {
            restore()
        }
    }

    private fun write(text: String) {
        if (text.isNotEmpty()) output.write(text.toByteArray())
    }

    companion object {
        private const val KEY_WAIT_MS = 100
        private const val LAST_ACTIONS_MS = 5_000

        /** The second screen without a cursor and without line breaks at its edge. It also marks what is pasted. */
        private const val ENTER = "\u001b[?1049h\u001b[?25l\u001b[?7l\u001b[?2004h"
        private const val LEAVE = "\u001b[0m\u001b[?2004l\u001b[?7h\u001b[?25h\u001b[?1049l"

        /** Null when input or output is no terminal, or one that cannot move its cursor. */
        fun open(): TerminalUi? {
            val terminal = Terminal()
            val able = terminal.terminalInfo.interactive && System.getenv("TERM").orEmpty() !in listOf("", "dumb")
            return if (able) TerminalUi(terminal) else null
        }
    }
}
