package dawr.app

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals

class TrayIconTest {
    /** As the tray draws it, outside of any window. */
    private fun draw(waiting: Int): List<Int> {
        val image = BufferedImage(44, 44, BufferedImage.TYPE_INT_ARGB)
        image.createGraphics().drawImage(TrayIcon(waiting).toAwtImage(Density(1f), LayoutDirection.Ltr, Size(44f, 44f)), 0, 0, 44, 44, null)
        return image.getRGB(0, 0, 44, 44, null, 0, 44).toList()
    }

    @Test
    fun `the icon shows how many tickets wait`() {
        val icons = listOf(0, 1, 2, 10).map(::draw)

        assertEquals(4, icons.toSet().size)
        assertEquals(draw(10), draw(25))
    }
}
