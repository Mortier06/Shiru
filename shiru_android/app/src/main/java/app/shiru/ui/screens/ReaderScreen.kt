package app.shiru.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.shiru.data.Article
import app.shiru.data.HttpError
import app.shiru.data.Readable
import app.shiru.data.site
import app.shiru.data.timeAgo
import app.shiru.ui.AppViewModel
import app.shiru.ui.LocalActions
import app.shiru.ui.Screen
import app.shiru.ui.components.BackLink
import app.shiru.ui.components.IconSquareButton
import app.shiru.ui.components.PrimaryButton
import app.shiru.ui.components.Problem
import app.shiru.ui.components.SecondaryButton
import app.shiru.ui.components.SkeletonText
import app.shiru.ui.components.StatusMessage
import app.shiru.ui.components.screentone
import app.shiru.ui.reader.Block
import app.shiru.ui.reader.Parsed
import app.shiru.ui.reader.parseArticle
import app.shiru.ui.theme.Icon
import app.shiru.ui.theme.Lucide
import app.shiru.ui.theme.Shiru
import app.shiru.ui.theme.text
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private sealed interface Loaded {
    data object Loading : Loaded
    data class Ready(val readable: Readable) : Loaded
    /** `notFound`: the server has no such article (cleaned up after 6 months) */
    data class Failed(val notFound: Boolean) : Loaded
}

/** The article's text style: a little larger than the lists, with room between lines */
private val Body = text(16.5f, lineHeight = 1.65f)

/**
 * An article as clean text, fetched from its web page by the server, without the site's
 * menus, ads and cookie banners.
 */
@Composable
fun ReaderScreen(vm: AppViewModel, screen: Screen.Reader, header: @Composable () -> Unit) {
    val store = vm.store
    val c = Shiru.colors
    var attempt by remember { mutableIntStateOf(0) }
    // Often already under way (the tap started it) or done (opened before)
    val loaded by produceState<Loaded>(Loaded.Loading, screen.source, screen.id, attempt) {
        value = Loaded.Loading
        value = try {
            Loaded.Ready(store.readables.load(screen.source, screen.id).await())
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Loaded.Failed(notFound = e is HttpError && e.status == 404)
        }
    }
    val readable = (loaded as? Loaded.Ready)?.readable
    // From the list: shown at once (and its saved state is the latest), while the text loads
    val article = screen.article ?: readable?.article
    val content = readable?.content

    // Opening an article marks it read, on every device
    LaunchedEffect(article?.key) { article?.let { store.read.set(it, true) } }

    val links = TextLinkStyles(SpanStyle(color = c.link, textDecoration = TextDecoration.Underline))
    val parsed by produceState<Parsed?>(null, content?.html, c.link) {
        value = content?.let { withContext(Dispatchers.Default) { parseArticle(it.html, article?.link ?: "", links) } }
    }

    val list = rememberLazyListState()
    PageList(list, header, reader = true) {
        item(key = "back", contentType = "back") { BackLink("Back", { vm.nav.pop() }, Modifier.padding(top = 14.dp, bottom = 4.dp)) }

        if (article == null) {
            item(key = "status", contentType = "message") {
                when (val l = loaded) {
                    is Loaded.Failed -> if (l.notFound) {
                        StatusMessage("This article isn’t stored anymore", "Articles are kept for 6 months, saved ones for good.")
                    } else {
                        StatusMessage("Couldn’t load the article", "Is the server reachable?", "Try again" to { attempt++ })
                    }
                    else -> SkeletonText(title = true)
                }
            }
            return@PageList
        }

        item(key = "head", contentType = "head") { ArticleHeader(vm, article, content?.minutes, content?.byline) }

        // The feed's description, in full, when the text below doesn't start with it
        val summary = article.summary
        val plain = parsed?.plain
        if (summary != null && loaded !is Loaded.Loading && (content == null || plain != null) &&
            (plain == null || !squash(plain).contains(squash(summary).take(60)))
        ) {
            item(key = "standfirst", contentType = "standfirst") {
                Text(summary, style = text(17f, lineHeight = 1.6f), color = c.ink, modifier = Modifier.padding(top = 20.dp))
            }
        }

        when (val l = loaded) {
            Loaded.Loading -> item(key = "loading", contentType = "loading") { SkeletonText() }
            is Loaded.Failed -> item(key = "failed", contentType = "problem") {
                Problem(Modifier.padding(top = 20.dp)) {
                    Column {
                        Text("Couldn’t load the article’s text.", style = text(13.5f, bold = true), color = c.alert)
                        Text("Offline, or the server didn’t answer.", style = text(13.5f), color = c.alert, modifier = Modifier.padding(top = 4.dp))
                        Text(
                            "Try again",
                            style = text(13.5f, bold = true).copy(textDecoration = TextDecoration.Underline),
                            color = c.alert,
                            modifier = Modifier.padding(top = 4.dp).clickableText { attempt++ },
                        )
                    }
                }
            }
            is Loaded.Ready -> if (content == null) {
                item(key = "nocontent", contentType = "problem") {
                    Problem(Modifier.padding(top = 20.dp)) {
                        Column {
                            Text(
                                "Shiru couldn’t get this article’s text; read it on ${site(article.link)}.",
                                style = text(13.5f, bold = true),
                                color = c.alert,
                            )
                            l.readable.problem?.let {
                                Text(it, style = text(13.5f), color = c.alert, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                }
            }
        }

        val blocks = parsed?.blocks
        if (blocks != null) {
            item(key = "gap", contentType = "gap") { Spacer(Modifier.height(4.dp)) }
            itemsIndexed(blocks, contentType = { _, block -> block::class }) { index, block ->
                BlockView(block, first = index == 0)
            }
        }

        // No dock while reading on a phone: Back at the end too
        if (loaded !is Loaded.Loading) {
            item(key = "end", contentType = "end") {
                val actions = LocalActions.current
                Row(Modifier.padding(top = 28.dp, bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton({ vm.nav.pop() }) {
                        Icon(Lucide.ChevronLeft, c.ink, size = 18.dp, stroke = 2.2f)
                        Text("Back", style = text(16f, bold = true), color = c.ink)
                    }
                    if (content != null) {
                        SecondaryButton({ actions.openLink(article.link) }, Modifier.weight(1f)) {
                            Text(site(article.link), style = text(16f, bold = true), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            Icon(Lucide.ExternalLink, c.ink, size = 16.dp, stroke = 2.2f)
                        }
                    } else {
                        PrimaryButton("Read on ${site(article.link)}", { actions.openLink(article.link) }, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun ArticleHeader(vm: AppViewModel, article: Article, minutes: Int?, byline: String?) {
    val store = vm.store
    val c = Shiru.colors
    val actions = LocalActions.current
    val saved = store.saved[article]
    val meta = listOfNotNull(article.published?.let { timeAgo(it, store.loadedAt.takeIf { t -> t > 0 } ?: System.currentTimeMillis()) }, minutes?.takeIf { it > 0 }?.let { "$it min read" })

    Column {
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                pushStyle(SpanStyle(color = c.ink, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold))
                append(article.source)
                pop()
                for (m in meta) append(" · $m")
            },
            style = text(13.5f),
            color = c.ink2,
        )
        Text(
            article.title,
            style = text(25f, lineHeight = 1.2f, bold = true).copy(letterSpacing = (-0.375).sp),
            color = c.ink,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (byline != null) {
            Text(
                if (byline.startsWith("by ", ignoreCase = true)) byline else "By $byline",
                style = text(14f),
                color = c.ink2,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton({ store.saved.toggle(article) }) {
                Icon(Lucide.Bookmark, c.ink, size = 18.dp, stroke = if (saved) 2.2f else 1.9f, fill = if (saved) c.spot else null)
                Text(if (saved) "Saved" else "Save", style = text(16f, bold = true), color = c.ink)
            }
            SecondaryButton({ actions.openLink(article.link) }) {
                Icon(Lucide.ExternalLink, c.ink, size = 18.dp)
                Text("Original", style = text(16f, bold = true), color = c.ink)
            }
            // Android's share sheet: Messages, WhatsApp, copy, …
            IconSquareButton(Lucide.Share, { actions.share(article.title, article.link) })
        }
    }
}

/** One block of the article, spaced as the web app's .reader styles */
@Composable
private fun BlockView(block: Block, first: Boolean, quoted: Boolean = false) {
    val c = Shiru.colors
    val color = if (quoted) c.ink2 else c.ink
    val gap = if (first) 0.dp else 16.dp
    when (block) {
        is Block.Paragraph -> Text(block.text, style = Body, color = color, modifier = Modifier.padding(top = gap))
        is Block.Heading -> Text(
            block.text,
            style = when (block.level) {
                1, 2 -> text(21.5f, lineHeight = 1.25f, bold = true)
                3 -> text(18.5f, lineHeight = 1.25f, bold = true)
                else -> text(16.5f, lineHeight = 1.3f, bold = true)
            },
            color = color,
            modifier = Modifier.padding(top = if (first) 0.dp else 26.dp, bottom = 0.dp),
        )
        is Block.Image -> ArticleImage(block, Modifier.padding(top = gap))
        is Block.Item -> Row(
            Modifier.padding(top = if (block.first && !first) 16.dp else 6.dp, start = (block.depth * 20).dp),
        ) {
            Text(block.marker, style = Body, color = color, modifier = Modifier.width(if (block.marker.length > 2) 30.dp else 22.dp))
            Text(block.text, style = Body, color = color, modifier = Modifier.weight(1f))
        }
        is Block.Quote -> Row(Modifier.padding(top = gap).height(IntrinsicSize.Min)) {
            Spacer(Modifier.width(3.dp).fillMaxHeight().background(c.spot))
            Column(Modifier.padding(start = 16.dp)) {
                block.blocks.forEachIndexed { i, inner -> BlockView(inner, first = i == 0, quoted = true) }
            }
        }
        is Block.Code -> Box(
            Modifier
                .padding(top = gap)
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(c.sheet)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Text(block.text, style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.5.sp, lineHeight = 22.sp), color = c.ink, softWrap = false)
        }
        is Block.Table -> Column(
            Modifier
                .padding(top = gap)
                .horizontalScroll(rememberScrollState())
                .border(1.dp, c.rule),
        ) {
            for (row in block.rows) {
                Row(Modifier.height(IntrinsicSize.Min)) {
                    for (cell in row) {
                        Text(
                            cell,
                            style = text(14f, lineHeight = 1.4f),
                            color = c.ink,
                            modifier = Modifier
                                .width(150.dp)
                                .fillMaxHeight()
                                .border(0.5.dp, c.rule)
                                .padding(horizontal = 9.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        }
        Block.Rule -> Spacer(Modifier.padding(top = gap).fillMaxWidth().height(1.dp).background(c.rule))
    }
}

/**
 * An image of the article in an inked frame. Its shape is known from its size attributes
 * or once it loads (screentone until then); small ones (icons) keep their own size.
 */
@Composable
private fun ArticleImage(block: Block.Image, modifier: Modifier) {
    val c = Shiru.colors
    var ratio by remember(block.url) {
        mutableStateOf(if (block.width != null && block.height != null) block.width.toFloat() / block.height else null)
    }
    var failed by remember(block.url) { mutableStateOf(false) }
    if (failed) return
    val small = block.width != null && block.width < 160
    val shape = RoundedCornerShape(3.dp)
    Column(modifier.fillMaxWidth()) {
        Box(
            Modifier
                .then(if (small) Modifier.width(block.width!!.dp) else Modifier.fillMaxWidth())
                .then(ratio?.let { Modifier.aspectRatio(it.coerceIn(0.3f, 4f)) } ?: Modifier.heightIn(min = 180.dp))
                .clip(shape)
                .screentone()
                .border(1.5.dp, c.frame, shape),
        ) {
            AsyncImage(
                model = block.url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onState = {
                    when (it) {
                        is AsyncImagePainter.State.Success -> {
                            val size = it.painter.intrinsicSize
                            if (ratio == null && size.width > 0 && size.height > 0) ratio = size.width / size.height
                        }
                        is AsyncImagePainter.State.Error -> failed = true
                        else -> Unit
                    }
                },
                modifier = Modifier.matchParentSize().padding(1.5.dp),
            )
        }
        block.caption?.let {
            Text(it, style = text(13.5f, lineHeight = 1.45f), color = c.ink2, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

private fun squash(text: String) = text.replace(Regex("\\s+"), " ").trim()

private fun Modifier.clickableText(onClick: () -> Unit) =
    clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
