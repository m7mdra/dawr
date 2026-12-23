package dawr.app

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TrayIconTest {
    /** As the tray draws it, outside of any window. */
    private fun draw(waiting: Int, template: Boolean): List<Int> {
        val image = BufferedImage(44, 44, BufferedImage.TYPE_INT_ARGB)
        image.createGraphics().drawImage(TrayIcon(waiting, template).toAwtImage(Density(1f), LayoutDirection.Ltr, Size(44f, 44f)), 0, 0, 44, 44, null)
        return image.getRGB(0, 0, 44, 44, null, 0, 44).toList()
    }

    private fun alpha(color: Int) = color ushr 24

    @Test
    fun `the icon shows how many tickets wait`() = listOf(true, false).forEach { template ->
        val icons = listOf(0, 1, 2, 10).map { draw(it, template) }

        assertEquals(4, icons.toSet().size)
        assertEquals(draw(10, template), draw(25, template))
    }

    @Test
    fun `a template is a shape without colors`() = listOf(0, 3, 10).forEach { waiting ->
        val icon = draw(waiting, template = true)

        assertEquals(setOf(0), icon.filter { alpha(it) > 0 }.map { it and 0xFFFFFF }.toSet())
        assertTrue(icon.count { alpha(it) == 255 } in 300..1_400, "the shape shows")
        assertTrue(icon.count { alpha(it) == 0 } > 500, "the menu bar shows through")
    }

    @Test
    fun `the template is the menu bar icon in the art folder`() {
        val art = ImageIO.read(File("../art/DawrMenuBar-44.png"))
        val differences = draw(0, template = true).mapIndexed { i, color -> abs(alpha(color) - alpha(art.getRGB(i % 44, i / 44))) }

        assertTrue(differences.average() < 3, "average difference ${differences.average()}")
    }

    @Test
    fun `without a template the icon has its own background`() = listOf(0, 3).forEach { waiting ->
        assertEquals(255, alpha(draw(waiting, template = false)[22 * 44 + 2]))
    }
}
