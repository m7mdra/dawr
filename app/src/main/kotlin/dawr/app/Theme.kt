package dawr.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp

/** Each color has one meaning, so a glance at the window tells who has what. */
class DeskColors(
    val background: Color,
    val surface: Color,
    val line: Color,
    val ink: Color,
    val muted: Color,
    val free: Color,
    val agent: Color,
    val person: Color,
    val personSurface: Color,
    val warning: Color,
)

private val light = DeskColors(
    background = Color(0xFFECEFED),
    surface = Color(0xFFFFFFFF),
    line = Color(0xFFD5DBD8),
    ink = Color(0xFF15201B),
    muted = Color(0xFF5A6761),
    free = Color(0xFF17794E),
    agent = Color(0xFF2A56C6),
    person = Color(0xFF945600),
    personSurface = Color(0xFFFFF5E0),
    warning = Color(0xFFB3341D),
)

private val dark = DeskColors(
    background = Color(0xFF111513),
    surface = Color(0xFF1B211E),
    line = Color(0xFF303935),
    ink = Color(0xFFE5ECE8),
    muted = Color(0xFF98A59F),
    free = Color(0xFF55C893),
    agent = Color(0xFF8CAEFF),
    person = Color(0xFFF1B552),
    personSurface = Color(0xFF2B2516),
    warning = Color(0xFFFF917B),
)

private val LocalDeskColors = staticCompositionLocalOf { light }

val colors: DeskColors
    @Composable get() = LocalDeskColors.current

object Type {
    val title = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold)
    val heading = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    val strong = body.copy(fontWeight = FontWeight.SemiBold)
    val small = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
    val code = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontFamily = FontFamily.Monospace)
}

@Composable
fun DeskTheme(inDark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val palette = if (inDark) dark else light
    val base = if (inDark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = palette.agent,
        onPrimary = palette.surface,
        background = palette.background,
        onBackground = palette.ink,
        surface = palette.surface,
        onSurface = palette.ink,
        onSurfaceVariant = palette.muted,
        surfaceContainer = palette.surface,
        surfaceContainerHigh = palette.surface,
        outline = palette.line,
        outlineVariant = palette.line,
        error = palette.warning,
    )
    MaterialTheme(colorScheme = scheme) {
        // The default size is for fingers.
        CompositionLocalProvider(LocalDeskColors provides palette, LocalMinimumInteractiveComponentSize provides Dp.Unspecified, content = content)
    }
}
