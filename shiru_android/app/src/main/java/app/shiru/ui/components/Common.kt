package app.shiru.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.shiru.ui.theme.Icon
import app.shiru.ui.theme.Lucide
import app.shiru.ui.theme.Shiru
import app.shiru.ui.theme.text
import kotlin.math.roundToInt

/** How the screen is laid out: set once at the top, from the window's size */
@Immutable
data class Layout(
    /** Tablets and wide windows: the tabs sit in the header, there's no dock */
    val wide: Boolean = false,
    /** Below 360 dp (small phones): shorter times, smaller thumbnails */
    val narrow: Boolean = false,
    /** Thumbnails get the wider 4:3 frame */
    val roomy: Boolean = false,
    /** Side margins of the lists: a centred column, but the whole width on a phone held sideways */
    val listStart: Dp = PageGutter,
    val listEnd: Dp = PageGutter,
    /** Side margins of the reader: always a comfortable line length */
    val readerStart: Dp = PageGutter,
    val readerEnd: Dp = PageGutter,
)

val LocalLayout = staticCompositionLocalOf { Layout() }

/** The page's side margin (more where a camera cut-out or rounded corner is) */
val PageGutter = 16.dp

/** The widest a column of text gets (42rem on the web) */
val MaxContent = 672.dp

/** Halftone dots, for placeholders and source tiles: one dot per 6 dp, drawn from a tile */
@Composable
fun Modifier.screentone(shape: Shape = RectangleShape): Modifier {
    val colors = Shiru.colors
    val density = LocalDensity.current
    val brush = remember(colors.tone, colors.paper, density.density) {
        val cell = (6 * density.density).roundToInt().coerceAtLeast(2)
        val tile = ImageBitmap(cell, cell)
        val canvas = Canvas(tile)
        canvas.drawRect(0f, 0f, cell.toFloat(), cell.toFloat(), Paint().apply { color = colors.paper })
        canvas.drawCircle(
            Offset(cell / 2f, cell / 2f),
            1.3f * density.density,
            Paint().apply {
                color = colors.tone
                isAntiAlias = true
            },
        )
        ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated))
    }
    return this.background(brush, shape)
}

/** A thin rule under (or over) a row */
fun Modifier.rule(color: Color, top: Boolean = false): Modifier = drawBehind {
    val y = if (top) 0f else size.height - 1.dp.toPx() / 2
    drawLine(color, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
}

private val Rounded = RoundedCornerShape(6.dp)

/** The yellow action button ("Try again") */
@Composable
fun PrimaryButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = Shiru.colors
    FramedButton(onClick, modifier, enabled, background = c.spot, border = if (c.dark) c.spot else c.ink) {
        Text(label, style = text(16f, bold = true), color = c.onSpot, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The plain framed button ("Load more", "Save") */
@Composable
fun SecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val c = Shiru.colors
    FramedButton(onClick, modifier, enabled, background = c.sheet, border = c.frame, content = content)
}

@Composable
fun SecondaryButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    SecondaryButton(onClick, modifier, enabled) {
        Text(label, style = text(16f, bold = true), color = Shiru.colors.ink, maxLines = 1)
    }
}

@Composable
private fun FramedButton(
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    background: Color,
    border: Color,
    padding: PaddingValues = PaddingValues(horizontal = 16.dp),
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .clip(Rounded)
            .background(background)
            .border(1.5.dp, border, Rounded)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(padding),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** A square framed button with only an icon (Share): the icon exactly in the middle */
@Composable
fun IconSquareButton(icon: Lucide, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Shiru.colors
    Box(
        modifier
            .size(44.dp)
            .clip(Rounded)
            .background(c.sheet)
            .border(1.5.dp, c.frame, Rounded)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, c.ink, size = 18.dp)
    }
}

/** A small round toggle or action (Hide read, Mark all read, Hide from Latest) */
@Composable
fun Pill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    on: Boolean = false,
    enabled: Boolean = true,
    icon: Lucide? = null,
) {
    val c = Shiru.colors
    Row(
        modifier
            .defaultMinSize(minHeight = 36.dp)
            .clip(CircleShape)
            .background(if (on) c.ink else Color.Transparent)
            .border(1.5.dp, if (on) c.ink else c.frame, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.4f)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = if (on) c.paper else c.ink
        if (icon != null) Icon(icon, color, size = 16.dp, stroke = 2f)
        Text(label, style = text(13.5f, bold = true), color = color, maxLines = 1)
    }
}

/** A message in place of a list: nothing there, or it couldn't load */
@Composable
fun StatusMessage(title: String, detail: String? = null, action: Pair<String, () -> Unit>? = null) {
    val c = Shiru.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = text(16f, bold = true), color = c.ink, textAlign = TextAlign.Center)
        if (detail != null) {
            Text(
                detail,
                style = text(14f),
                color = c.ink2,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (action != null) PrimaryButton(action.first, action.second, Modifier.padding(top = 14.dp))
    }
}

/** A red note with a bar on the left: something isn't working */
@Composable
fun Problem(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val c = Shiru.colors
    Box(
        modifier
            .padding(bottom = 14.dp)
            .fillMaxWidth()
            .background(c.alert.copy(alpha = 0.08f))
            .drawBehind { drawRect(c.alert, size = size.copy(width = 3.dp.toPx())) }
            .padding(start = 15.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
    ) {
        content()
    }
}

/** "‹ Sources": back to where this page was opened from */
@Composable
fun BackLink(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Shiru.colors
    Row(
        modifier
            .offset(x = (-4).dp)
            .clip(RoundedCornerShape(4.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Lucide.ChevronLeft, c.link, size = 16.dp, stroke = 2.2f)
        Text(label, style = text(14f), color = c.link)
    }
}

@Composable
fun PageTitle(title: String, back: Pair<String, () -> Unit>? = null) {
    Column(Modifier.padding(top = 18.dp, bottom = 12.dp)) {
        if (back != null) BackLink(back.first, back.second, Modifier.padding(bottom = 2.dp))
        Text(title, style = text(22f, lineHeight = 1.25f, bold = true), color = Shiru.colors.ink)
    }
}

/** Placeholder rows in screentone while articles load */
@Composable
fun SkeletonRow() {
    val c = Shiru.colors
    Column(
        Modifier
            .fillMaxWidth()
            .rule(c.rule)
            .padding(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Spacer(Modifier.width(112.dp).height(12.dp).screentone(RoundedCornerShape(2.dp)))
        Spacer(Modifier.fillMaxWidth(0.92f).height(16.dp).screentone(RoundedCornerShape(2.dp)))
        Spacer(Modifier.fillMaxWidth(0.66f).height(16.dp).screentone(RoundedCornerShape(2.dp)))
    }
}

/** Lines in screentone while the server fetches an article */
@Composable
fun SkeletonText(title: Boolean = false) {
    Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (title) Spacer(Modifier.padding(bottom = 14.dp).fillMaxWidth(0.8f).height(28.dp).screentone(RoundedCornerShape(2.dp)))
        for (w in listOf(11, 12, 10, 12, 7)) {
            Spacer(Modifier.fillMaxWidth(w / 12f).height(16.dp).screentone(RoundedCornerShape(2.dp)))
        }
    }
}

/** A short note above the dock ("Marked 40 as read · Undo") */
@Composable
fun Toast(text: String, action: Pair<String, () -> Unit>?, modifier: Modifier = Modifier) {
    val c = Shiru.colors
    Row(
        modifier
            .shadowed(CircleShape, 14.dp)
            .clip(CircleShape)
            .background(c.dock)
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = text(14f),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).padding(vertical = 8.dp, horizontal = 0.dp).padding(end = 10.dp),
        )
        if (action != null) {
            Text(
                action.first,
                style = text(14f, bold = true),
                color = c.spot,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = action.second)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

/** The floating shadow under the dock and the toast */
fun Modifier.shadowed(shape: Shape, elevation: Dp): Modifier = shadow(
    elevation = elevation,
    shape = shape,
    ambientColor = Color.Black.copy(alpha = 0.3f),
    spotColor = Color.Black.copy(alpha = 0.4f),
)

/**
 * Sticks out `top` above and `end` past its place without taking that room (a negative
 * margin): a large touch target that doesn't push the rest of the layout around
 */
fun Modifier.overhang(top: Dp = 0.dp, end: Dp = 0.dp): Modifier = layout { measurable, constraints ->
    val topPx = top.roundToPx()
    val endPx = end.roundToPx()
    val placeable = measurable.measure(constraints.copy(maxWidth = constraints.maxWidth + endPx))
    layout((placeable.width - endPx).coerceAtLeast(0), (placeable.height - topPx).coerceAtLeast(0)) {
        placeable.place(0, -topPx)
    }
}
