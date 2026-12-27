package dawr.tui

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecondScreenTest {
    private val output = ByteArrayOutputStream()
    private var time = 0L

    @Test
    fun `nothing is drawn on the screen of the person after the end`() {
        val screen = SecondScreen(output) { time }
        assertTrue(screen.write("cards"))
        screen.leave()
        screen.leave()
        assertFalse(screen.write("more cards"))

        assertEquals("${SecondScreen.ENTER}cards${SecondScreen.LEAVE}", "$output")
    }

    @Test
    fun `a terminal that is gone is noticed while nothing changes`() {
        var gone = false
        val screen = SecondScreen(object : OutputStream() {
            override fun write(byte: Int) = if (gone) throw IOException("Input/output error") else output.write(byte)
        }) { time }
        gone = true
        assertTrue(screen.write(""), "nobody has looked yet")
        time += 1_000
        assertFalse(screen.write(""))
        screen.leave()
    }

    @Test
    fun `a look at the terminal changes nothing on it`() {
        val screen = SecondScreen(output) { time }
        output.reset()
        repeat(100) {
            time += 100
            assertTrue(screen.write(""))
        }

        assertEquals("\u001b[0m".repeat(10), "$output")
    }
}
