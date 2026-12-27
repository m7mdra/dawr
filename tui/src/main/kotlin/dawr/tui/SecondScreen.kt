package dawr.tui

import java.io.IOException
import java.io.OutputStream

/** The second screen of the terminal, so what was there before comes back. [clock] is in milliseconds. */
internal class SecondScreen(private val output: OutputStream, private val clock: () -> Long) {
    private var left = false
    private var lastWrite = 0L

    init {
        write(ENTER)
    }

    /** False when the terminal is gone or this screen was left. Only a write shows the first, so an empty [text] now and then sends [NOTHING]. */
    @Synchronized
    fun write(text: String): Boolean {
        if (left) return false
        if (text.isEmpty() && clock() - lastWrite < LOOK_MS) return true
        lastWrite = clock()
        return send(text.ifEmpty { NOTHING })
    }

    @Synchronized
    fun leave() {
        if (!left) send(LEAVE)
        left = true
    }

    private fun send(text: String) = try {
        output.write(text.toByteArray())
        true
    } catch (_: IOException) {
        false
    }

    companion object {
        private const val LOOK_MS = 1_000
        private const val NOTHING = "\u001b[0m"

        /** Without a cursor and without line breaks at the edge. It also marks what is pasted. */
        const val ENTER = "\u001b[?1049h\u001b[?25l\u001b[?7l\u001b[?2004h"
        const val LEAVE = "\u001b[0m\u001b[?2004l\u001b[?7h\u001b[?25h\u001b[?1049l"
    }
}
