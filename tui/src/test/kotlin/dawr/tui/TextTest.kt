package dawr.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TextTest {
    private fun shown(text: String) = clusters(text).joinToString("") { it.text }

    @Test
    fun `text cannot control the terminal`() {
        assertEquals(" [31mred [0m", shown("\u001b[31mred\u001b[0m"))
        assertEquals("a b c d", shown("a\nb\rc\u0085d"))
        assertEquals("title ", shown("title\u0007"))
        assertEquals("Pixel evil", shown("\u202EPixel\u2066 evil\u200B\uFEFF"))
        assertEquals("ab", shown("a\uD800b"))
        val everything = (0..0x2FFFF).filterNot { it in 0xD800..0xDFFF }.joinToString("") { String(Character.toChars(it)) }
        assertTrue(clusters(everything).none { cluster -> cluster.text.any { it.isISOControl() } })
    }

    @Test
    fun `each character has the width that a terminal gives it`() {
        assertEquals(5, widthOfText("Pixel"))
        assertEquals(4, widthOfText("\u624B\u673A"))
        assertEquals(1, widthOfText("e\u0301"))
        assertEquals(2, widthOfText("\uD83D\uDCF1"))
        assertEquals(2, widthOfText("\uD83D\uDC69\u200D\uD83D\uDCBB"))
        assertEquals(2, widthOfText("\u2764\uFE0F"))
        assertEquals(0, widthOfText("\u0301"))
    }

    @Test
    fun `long text gets dots`() {
        assertEquals("Pixel 8", shorten("Pixel 8", 7))
        assertEquals("Pixel\u2026", shorten("Pixel 8 Pro", 7))
        assertEquals("\u624B\u2026", shorten("\u624B\u673A\u624B", 4))
        assertEquals("", shorten("Pixel", 0))
        assertEquals("8 Pro", endOf("Pixel 8 Pro", 5))
    }

    @Test
    fun `lines break between words, and in a word that is too long`() {
        assertEquals(listOf("one login", "test"), wrap("one login test", 9))
        assertEquals(listOf("one", "login"), wrap("one login", 5))
        assertEquals(listOf("connect", "edDebug"), wrap("connectedDebug", 7))
        assertEquals(listOf("one", "login\u2026"), wrap("one login test now", 6, maxLines = 2))
        assertEquals(emptyList(), wrap("  ", 6))
        for (width in 1..20) assertTrue(wrap("a word that is longer than \u624B\u673A others", width).all { widthOfText(it) <= maxOf(width, 2) })
    }
}
