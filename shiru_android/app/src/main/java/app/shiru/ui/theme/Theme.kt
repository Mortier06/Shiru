package app.shiru.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import app.shiru.R

/** Same look as the web app: newsprint, ink and one spot colour (yellow). */
@Immutable
data class Colors(
    val paper: Color,
    /** Raised surfaces: inputs */
    val sheet: Color,
    val ink: Color,
    /** Secondary text */
    val ink2: Color,
    /** Screentone dots */
    val tone: Color,
    val rule: Color,
    /** The one colour: active tab, primary actions, new articles */
    val spot: Color,
    val onSpot: Color,
    val alert: Color,
    val link: Color,
    val dock: Color,
    val dockText: Color,
    val frame: Color,
    val dark: Boolean,
)

val LightColors = Colors(
    paper = Color(0xFFEDEFEE),
    sheet = Color(0xFFFFFFFF),
    ink = Color(0xFF000000),
    ink2 = Color(0xFF4A4F55),
    tone = Color(0xFFB5BBC1),
    rule = Color(0xFFD4D8D9),
    spot = Color(0xFFFFD60A),
    onSpot = Color(0xFF000000),
    alert = Color(0xFFD92B22),
    link = Color(0xFF1D4ED8),
    dock = Color(0xFF000000),
    dockText = Color(0xFFC9CED3),
    frame = Color(0xFF000000),
    dark = false,
)

val DarkColors = Colors(
    paper = Color(0xFF000000),
    sheet = Color(0xFF16181B),
    ink = Color(0xFFF1F2EF),
    ink2 = Color(0xFFA2A8AE),
    tone = Color(0xFF464B52),
    rule = Color(0xFF25282C),
    spot = Color(0xFFFFD60A),
    onSpot = Color(0xFF000000),
    alert = Color(0xFFFF5C50),
    link = Color(0xFF8FB0FF),
    dock = Color(0xFF1D2024),
    dockText = Color(0xFFA2A8AE),
    frame = Color(0xFF3A3E44),
    dark = true,
)

val Quattro = FontFamily(
    Font(R.font.quattro_regular, FontWeight.Normal),
    Font(R.font.quattro_bold, FontWeight.Bold),
)

/** Text as on the web: line height from the font size, no extra padding above and below */
fun text(size: Float, lineHeight: Float = 1.5f, bold: Boolean = false) = TextStyle(
    fontFamily = Quattro,
    fontSize = size.sp,
    lineHeight = (size * lineHeight).sp,
    fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
    // Material's text styles add tracking; the web app has none
    letterSpacing = 0.sp,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

val LocalColors = staticCompositionLocalOf { LightColors }

object Shiru {
    val colors: Colors
        @Composable get() = LocalColors.current
}

@Composable
fun ShiruTheme(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) DarkColors else LightColors
    // Material only for what it draws itself (text field cursor, ripples, pull to refresh)
    val scheme = if (colors.dark) {
        darkColorScheme(primary = colors.link, background = colors.paper, surface = colors.paper, onSurface = colors.ink)
    } else {
        lightColorScheme(primary = colors.link, background = colors.paper, surface = colors.paper, onSurface = colors.ink)
    }
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalColors provides colors,
            LocalContentColor provides colors.ink,
            LocalTextSelectionColors provides TextSelectionColors(colors.link, colors.link.copy(alpha = 0.3f)),
            content = content,
        )
    }
}
