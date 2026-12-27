package dawr.tui

import com.github.ajalt.mordant.input.KeyboardEvent

internal sealed interface Key {
    data class Typed(val text: String) : Key

    enum class Named : Key { UP, DOWN, LEFT, RIGHT, PAGE_UP, PAGE_DOWN, HOME, END, ENTER, ESCAPE, TAB, BACK_TAB, BACKSPACE, CLEAR, REDRAW, QUIT, PASTE_START, PASTE_END }
}

private val named = mapOf(
    "ArrowUp" to Key.Named.UP, "ArrowDown" to Key.Named.DOWN, "ArrowLeft" to Key.Named.LEFT, "ArrowRight" to Key.Named.RIGHT,
    "PageUp" to Key.Named.PAGE_UP, "PageDown" to Key.Named.PAGE_DOWN, "Home" to Key.Named.HOME, "End" to Key.Named.END,
    "Enter" to Key.Named.ENTER, "Escape" to Key.Named.ESCAPE, "Backspace" to Key.Named.BACKSPACE,
    "PasteStart" to Key.Named.PASTE_START, "PasteEnd" to Key.Named.PASTE_END,
)

/** Null for a key that means nothing here. */
internal fun KeyboardEvent.toKey(): Key? = when {
    key == "Tab" -> if (shift) Key.Named.BACK_TAB else Key.Named.TAB
    ctrl -> when (key) {
        "c" -> Key.Named.QUIT
        "l" -> Key.Named.REDRAW
        "u" -> Key.Named.CLEAR
        else -> null
    }
    key in named -> named[key]
    alt || key.codePointCount(0, key.length) != 1 -> null
    else -> Key.Typed(key)
}
