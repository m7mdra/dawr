package dawr.tui

import com.github.ajalt.mordant.input.KeyboardEvent
import kotlin.test.Test
import kotlin.test.assertEquals

class KeysTest {
    @Test
    fun `the keys of a keyboard have a meaning or none`() {
        val keys = mapOf(
            KeyboardEvent("a") to Key.Typed("a"),
            KeyboardEvent("R", shift = true) to Key.Typed("R"),
            KeyboardEvent(" ") to Key.Typed(" "),
            KeyboardEvent("\u0647") to Key.Typed("\u0647"),
            KeyboardEvent("\uD83D\uDCF1") to Key.Typed("\uD83D\uDCF1"),
            KeyboardEvent("ArrowDown") to Key.Named.DOWN,
            KeyboardEvent("Enter") to Key.Named.ENTER,
            KeyboardEvent("Tab") to Key.Named.TAB,
            KeyboardEvent("Tab", shift = true) to Key.Named.BACK_TAB,
            KeyboardEvent("c", ctrl = true) to Key.Named.QUIT,
            KeyboardEvent("r", ctrl = true) to null,
            KeyboardEvent("r", alt = true) to null,
            KeyboardEvent("F5") to null,
            KeyboardEvent("Unidentified") to null,
        )

        assertEquals(keys, keys.mapValues { (event, _) -> event.toKey() })
    }
}
