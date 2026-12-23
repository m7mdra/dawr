package dawr.app

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp

/** Shows how many tickets wait, or a turning arrow. It has its own background, so it shows on a light and a dark menu bar. */
class TrayIcon(private val waiting: Int) : Painter() {
    // The tray is not part of a window, so there is no measurer to inherit.
    private val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)

    override val intrinsicSize = Size(64f, 64f)

    override fun DrawScope.onDraw() {
        drawRoundRect(if (waiting == 0) Color(0xFF17794E) else Color(0xFFB86A00), cornerRadius = CornerRadius(size.width * 0.24f))
        if (waiting == 0) arrow() else count()
    }

    private fun DrawScope.arrow() {
        val ring = size.width * 0.5f
        val start = (size.width - ring) / 2
        drawArc(Color.White, -50f, 290f, false, Offset(start, start), Size(ring, ring), style = Stroke(size.width * 0.1f, cap = StrokeCap.Round))
        val tip = Path().apply {
            moveTo(size.width * 0.47f, size.height * 0.1f)
            lineTo(size.width * 0.47f, size.height * 0.42f)
            lineTo(size.width * 0.27f, size.height * 0.26f)
            close()
        }
        drawPath(tip, Color.White)
    }

    private fun DrawScope.count() {
        val text = if (waiting > 9) "9+" else "$waiting"
        val style = TextStyle(Color.White, (size.width * if (waiting > 9) 0.52f else 0.7f).sp, FontWeight.Bold)
        val laidOut = measurer.measure(text, style, maxLines = 1, softWrap = false)
        drawText(laidOut, topLeft = Offset((size.width - laidOut.size.width) / 2, (size.height - laidOut.size.height) / 2))
    }
}
