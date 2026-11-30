package app.shiru.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.shiru.data.Article
import app.shiru.data.isNew
import app.shiru.data.timeAgo
import app.shiru.ui.theme.Icon
import app.shiru.ui.theme.Lucide
import app.shiru.ui.theme.Shiru
import app.shiru.ui.theme.text
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter

/** What every card needs besides its article: changes rarely, so cards rarely redraw */
class CardInfo(
    val loadedAt: Long,
    val newSince: Long,
    val saved: (Article) -> Boolean,
    val read: (Article) -> Boolean,
    val toggleSaved: (Article) -> Unit,
    /** A finger went down on the article: the reader's text can start loading */
    val prefetch: (Article) -> Unit,
    val open: (Article) -> Unit,
)

/**
 * One article in a list: source and time, title, two lines of its description (a tap
 * shows the rest) and the thumbnail. A tap anywhere else opens it in the reader.
 */
@Composable
fun ArticleCard(article: Article, info: CardInfo, showSource: Boolean = true) {
    val c = Shiru.colors
    val layout = LocalLayout.current
    val saved = info.saved(article)
    val read = info.read(article)
    val press = remember { MutableInteractionSource() }

    // The server starts fetching the text as soon as the press registers (a scroll
    // isn't one), while the tap is still going on
    LaunchedEffect(press, article.key) {
        press.interactions.collect { if (it is PressInteraction.Press) info.prefetch(article) }
    }

    Row(
        Modifier
            .fillMaxWidth()
            .rule(c.rule)
            .clickable(interactionSource = press, indication = androidx.compose.material3.ripple(color = c.ink)) {
                info.open(article)
            }
            .padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Top) {
                // One line: a source name too long for it ends in "…", so the time and the
                // bookmark always fit
                Row(Modifier.weight(1f).padding(top = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (showSource) {
                        Text(
                            article.source,
                            style = text(13.5f, bold = true),
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (article.published != null) {
                        if (showSource) Text(" · ", style = text(13.5f), color = c.ink2)
                        val fresh = isNew(article, info.newSince) && !read
                        Text(
                            timeAgo(article.published, info.loadedAt, short = layout.narrow),
                            style = text(13.5f),
                            color = if (fresh) c.onSpot else c.ink2,
                            maxLines = 1,
                            softWrap = false,
                            modifier = if (fresh) {
                                Modifier.background(c.spot, RoundedCornerShape(2.dp)).padding(horizontal = 4.dp)
                            } else {
                                Modifier
                            },
                        )
                    }
                }
                Box(
                    Modifier
                        .overhang(top = 8.dp, end = 8.dp)
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) { info.toggleSaved(article) }
                        .semantics { contentDescription = if (saved) "Remove from Saved" else "Save" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Lucide.Bookmark,
                        if (saved) c.ink else c.ink2,
                        size = 18.dp,
                        stroke = if (saved) 2.2f else 1.9f,
                        fill = if (saved) c.spot else null,
                    )
                }
            }
            // Read: the title fades, so what's new stands out
            Text(
                article.title,
                style = text(16f, lineHeight = 1.3f, bold = true),
                color = if (read) c.ink2 else c.ink,
                modifier = Modifier.padding(top = 2.dp),
            )
            if (article.summary != null) Summary(article.summary)
        }
        if (article.image != null) Thumbnail(article.image, faded = read)
    }
}

/**
 * The description, two lines at most. When it's longer, a tap on it shows all of it
 * (and a second tap folds it again) instead of opening the article.
 */
@Composable
private fun Summary(summary: String, modifier: Modifier = Modifier) {
    val c = Shiru.colors
    var open by remember(summary) { mutableStateOf(false) }
    var cut by remember(summary) { mutableStateOf(false) }
    val style = text(14f)

    Box(
        modifier
            .padding(top = 4.dp)
            .then(
                if (cut || open) {
                    Modifier.clickable(
                        interactionSource = null,
                        indication = null,
                        onClickLabel = if (open) "Show less of the description" else "Show the whole description",
                    ) { open = !open }
                } else {
                    Modifier
                },
            ),
    ) {
        Text(
            if (open) {
                buildAnnotatedString {
                    append(summary)
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = c.ink)) { append(" less") }
                }
            } else {
                buildAnnotatedString { append(summary) }
            },
            style = style,
            color = c.ink2,
            maxLines = if (open) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Clip,
            onTextLayout = { if (!open) cut = it.hasVisualOverflow },
        )
        if (cut && !open) {
            // Over the end of the second line, fading the text out under it
            Text(
                "more",
                style = text(14f, bold = true),
                color = c.ink,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .background(Brush.horizontalGradient(0f to Color.Transparent, 0.55f to c.paper))
                    .padding(start = 44.dp),
            )
        }
    }
}

/** The article's image in an inked frame, screentone showing until it loads */
@Composable
private fun Thumbnail(url: String, faded: Boolean) {
    val c = Shiru.colors
    val layout = LocalLayout.current
    var failed by remember(url) { mutableStateOf(false) }
    if (failed) return
    val shape = RoundedCornerShape(3.dp)

    Box(
        Modifier
            .padding(top = 4.dp)
            .width(if (layout.roomy) 112.dp else if (layout.narrow) 64.dp else 76.dp)
            .aspectRatio(if (layout.roomy) 4f / 3f else 1f)
            .graphicsLayer { alpha = if (faded) 0.55f else 1f }
            .clip(shape)
            .screentone()
            .border(1.5.dp, c.frame, shape),
    ) {
        AsyncImage(
            model = url,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            onState = { if (it is AsyncImagePainter.State.Error) failed = true },
            modifier = Modifier.fillMaxSize().padding(1.5.dp),
        )
    }
}
