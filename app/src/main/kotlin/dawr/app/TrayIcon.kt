package dawr.app

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp

/** The phone in front has the device, and the two behind it wait. The numbers fit a square of 22 x 22, as in `art/DawrMenuBar.svg`. */
private val PHONES = listOf(
    Path().apply {
        fillType = PathFillType.EvenOdd
        addRoundRect(RoundRect(2f, 3f, 11f, 19f, CornerRadius(2f)))
        addRoundRect(RoundRect(5f, 5f, 8f, 6f, CornerRadius(0.5f)))
    } to 1f,
    phoneBehind(Rect(12f, 5f, 16f, 17f)) to 0.6f,
    phoneBehind(Rect(17f, 6f, 20f, 16f)) to 0.35f,
)

private fun phoneBehind(rect: Rect) = Path().apply { addRoundRect(RoundRect(rect, topRight = CornerRadius(1.5f), bottomRight = CornerRadius(1.5f))) }

/**
 * Shows how many tickets wait, or the phones. A [template] is only a shape, which macOS colors for its menu bar. Other
 * systems do not do that, so the icon has its own background there.
 */
class TrayIcon(private val waiting: Int, private val template: Boolean) : Painter() {
    // The tray is not part of a window, so there is no measurer to inherit.
    private val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)

    override val intrinsicSize = Size(64f, 64f)

    override fun DrawScope.onDraw() {
        if (template) {
            if (waiting == 0) phones(Color.Black) else drawRoundRect(Color.Black, Offset(size.width / 11, size.height / 11), size * (9 / 11f), CornerRadius(size.width * 0.2f))
        } else {
            drawRoundRect(if (waiting == 0) Color(0xFF17794E) else Color(0xFFB86A00), cornerRadius = CornerRadius(size.width * 0.24f))
            if (waiting == 0) scale(0.8f) { phones(Color.White) }
        }
        // In a template the number is a hole.
        if (waiting > 0) count(if (template) BlendMode.DstOut else BlendMode.SrcOver)
    }

    private fun DrawScope.phones(color: Color) = scale(size.width / 22, Offset.Zero) {
        PHONES.forEach { (phone, alpha) -> drawPath(phone, color, alpha) }
    }

    private fun DrawScope.count(blend: BlendMode) {
        val text = if (waiting > 9) "9+" else "$waiting"
        val style = TextStyle(Color.White, (size.width * if (waiting > 9) 0.52f else 0.7f).sp, FontWeight.Bold)
        val laidOut = measurer.measure(text, style, maxLines = 1, softWrap = false)
        drawText(laidOut, topLeft = Offset((size.width - laidOut.size.width) / 2, (size.height - laidOut.size.height) / 2), blendMode = blend)
    }
}
