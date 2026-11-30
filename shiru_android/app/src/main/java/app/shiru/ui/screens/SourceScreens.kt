package app.shiru.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.shiru.data.SourceSummary
import app.shiru.data.Status
import app.shiru.data.isMuted
import app.shiru.data.summarizeSources
import app.shiru.data.timeAgo
import app.shiru.ui.AppViewModel
import app.shiru.ui.Screen
import app.shiru.ui.components.Empty
import app.shiru.ui.components.More
import app.shiru.ui.components.PageTitle
import app.shiru.ui.components.Pill
import app.shiru.ui.components.Problem
import app.shiru.ui.components.SecondaryButton
import app.shiru.ui.components.StatusMessage
import app.shiru.ui.components.TextField
import app.shiru.ui.components.articleItems
import app.shiru.ui.components.rule
import app.shiru.ui.components.screentone
import app.shiru.ui.rememberCardInfo
import app.shiru.ui.theme.Icon
import app.shiru.ui.theme.Lucide
import app.shiru.ui.theme.Shiru
import app.shiru.ui.theme.text

@Composable
fun SourcesScreen(vm: AppViewModel, header: @Composable () -> Unit) {
    val store = vm.store
    val state = vm.sources
    val c = Shiru.colors
    val articles = store.articles
    val feeds = store.feeds
    val sources = remember(articles, feeds) { summarizeSources(articles, feeds) }
    val failing = sources.count { it.failing != null }

    // Opened from Latest's "3 muted": down to the muted words
    LaunchedEffect(state.showMuted, store.status) {
        if (state.showMuted && store.status == Status.Ready) {
            state.showMuted = false
            val index = state.list.layoutInfo.totalItemsCount - 1
            if (index > 0) state.list.animateScrollToItem(index)
        }
    }

    PageList(state.list, header) {
        item(key = "title", contentType = "title") { PageTitle("Sources") }
        when {
            store.status == Status.Error -> item(contentType = "message") {
                StatusMessage("Couldn’t load sources", store.error, "Try again" to store::reload)
            }
            store.status == Status.Ready && sources.isEmpty() -> item(contentType = "message") {
                StatusMessage("No sources yet", "Add feeds to feeds.toml in the API.")
            }
            else -> {
                if (failing > 0) {
                    item(key = "failing", contentType = "problem") {
                        Problem {
                            Text(
                                (if (failing == 1) "1 feed isn’t" else "$failing feeds aren’t") +
                                    " updating. The articles from ${if (failing == 1) "its" else "their"} last successful fetch are still shown.",
                                style = text(13.5f),
                                color = c.alert,
                            )
                        }
                    }
                }
                item(contentType = "rule") { Spacer(Modifier.fillMaxWidth().height(1.dp).rule(c.rule, top = true)) }
                items(sources, key = { "source:" + it.name }, contentType = { "source" }) { source ->
                    SourceRow(source, hidden = source.name in store.mutes.sources, loadedAt = store.loadedAt) {
                        vm.nav.push(Screen.Source(source.name))
                    }
                }
                item(key = "muted", contentType = "muted") { MutedWords(vm) }
            }
        }
    }
}

/** An inked panel with screentone and the source's initial, its name and how it's doing */
@Composable
private fun SourceRow(source: SourceSummary, hidden: Boolean, loadedAt: Long, onClick: () -> Unit) {
    val c = Shiru.colors
    Row(
        Modifier
            .fillMaxWidth()
            .rule(c.rule)
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(52.dp)) {
            Box(
                Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .screentone()
                    .border(1.5.dp, c.frame, RoundedCornerShape(3.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    source.name.take(1),
                    style = text(24f, lineHeight = 1.2f, bold = true).copy(shadow = Shadow(c.paper, blurRadius = 8f)),
                    color = c.ink,
                )
            }
            if (source.failing != null) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 6.dp, y = (-6).dp)
                        .size(14.dp)
                        .background(c.paper, CircleShape)
                        .padding(2.dp)
                        .background(c.alert, CircleShape),
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                source.name,
                style = text(16f, lineHeight = 1.3f, bold = true),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val failing = source.failing
            Text(
                when {
                    failing != null -> "Not updating" +
                        (failing.lastSuccess?.let { ", last worked ${timeAgo(it, loadedAt)}" } ?: ", has never worked")
                    hidden -> "Hidden from Latest"
                    else -> "${source.count} ${if (source.count == 1) "article" else "articles"}" +
                        (source.latest?.let { ", newest ${timeAgo(it, loadedAt)}" } ?: "")
                },
                style = text(13.5f),
                color = if (failing != null) c.alert else c.ink2,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Icon(Lucide.ChevronRight, c.ink2, size = 20.dp)
    }
}

/** The words that hide articles, to add to and remove from */
@Composable
private fun MutedWords(vm: AppViewModel) {
    val store = vm.store
    val c = Shiru.colors
    val word = vm.sources.word
    val mutes = store.mutes

    fun add() {
        val w = word.text.toString().trim()
        if (w.isEmpty()) return
        if (mutes.words.none { it.equals(w, ignoreCase = true) }) store.changeMutes(mutes.copy(words = mutes.words + w))
        word.clearText()
    }

    Column(Modifier.padding(top = 36.dp)) {
        Text("Muted words", style = text(17f, bold = true), color = c.ink)
        Text(
            "Articles with one of these in the title are hidden from Latest and the source pages. A word also " +
                "hides longer words that start with it. To hide a whole source from Latest, open it above.",
            style = text(14f),
            color = c.ink2,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(
                word,
                placeholder = "A word or a few, e.g. voetbal",
                label = "Word to mute",
                imeAction = ImeAction.Done,
                maxLength = 80,
                onSubmit = ::add,
                modifier = Modifier.weight(1f),
            )
            SecondaryButton("Mute", ::add, enabled = word.text.isNotBlank())
        }
        if (mutes.words.isNotEmpty()) {
            FlowRow(
                Modifier.padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (w in mutes.words) {
                    Row(
                        Modifier
                            .clip(CircleShape)
                            .background(c.sheet)
                            .border(1.5.dp, c.frame, CircleShape)
                            .padding(start = 12.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(w, style = text(14f, bold = true), color = c.ink)
                        Box(
                            Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) {
                                    store.changeMutes(mutes.copy(words = mutes.words - w))
                                }
                                .semantics { contentDescription = "Unmute $w" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Lucide.X, c.ink2, size = 16.dp, stroke = 2.2f)
                        }
                    }
                }
            }
        }
    }
}

/** One source: everything the server has from it, page by page */
@Composable
fun SourceScreen(vm: AppViewModel, name: String, header: @Composable () -> Unit) {
    val store = vm.store
    val state = vm.source(name)
    val list = state.articles
    val c = Shiru.colors
    val info = rememberCardInfo(vm)
    LaunchedEffect(list) { list.show() }

    val feed = store.feeds.find { it.name == name }
    val mutes = store.mutes
    // Muted words hide articles here too; the source itself being muted only affects Latest
    val shown = remember(list.articles, mutes) { list.articles.filter { !isMuted(it, mutes, sources = false) } }
    val hiddenHere = list.articles.size - shown.size
    val mutedSource = name in mutes.sources

    PageList(state.list, header) {
        item(key = "title", contentType = "title") { PageTitle(name, back = "Sources" to { vm.nav.pop() }) }
        if (feed?.error != null) {
            item(key = "problem", contentType = "problem") {
                Problem {
                    Column {
                        Text(
                            "This feed isn’t updating" +
                                (feed.lastSuccess?.let { "; it last worked ${timeAgo(it, store.loadedAt)}." } ?: " and has never worked."),
                            style = text(13.5f, bold = true),
                            color = c.alert,
                        )
                        Text(feed.error, style = text(13.5f), color = c.alert, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
        if (list.status == Status.Ready && list.total > 0) {
            item(key = "count", contentType = "lede") {
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = c.ink)) {
                            append("${list.total} ${if (list.total == 1) "article" else "articles"}")
                        }
                        append(" from the last 6 months")
                        if (hiddenHere > 0) append(", $hiddenHere hidden by muted words")
                        append(".")
                    },
                    style = text(16f),
                    color = c.ink2,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
            }
        }
        item(key = "mute", contentType = "pill") {
            Pill(
                if (mutedSource) "Hidden from Latest: show again" else "Hide from Latest",
                {
                    store.changeMutes(
                        mutes.copy(sources = if (mutedSource) mutes.sources - name else mutes.sources + name),
                    )
                },
                Modifier.padding(bottom = 14.dp),
                icon = if (mutedSource) Lucide.EyeOff else Lucide.Eye,
            )
        }
        articleItems(
            shown,
            list.status,
            info,
            error = list.error,
            onRetry = list::retry,
            showSource = false,
            empty = if (feed?.error != null) Empty("No articles to show") else Empty(),
            more = if (list.hasMore) More(list.loadingMore, list::loadMore) else null,
        )
    }
}

@Composable
fun SavedScreen(vm: AppViewModel, header: @Composable () -> Unit) {
    val state = vm.saved
    val saved = state.articles
    val c = Shiru.colors
    val info = rememberCardInfo(vm)
    // Fetched each time the tab is shown
    LaunchedEffect(saved) { saved.load() }

    PageList(state.list, header) {
        item(key = "title", contentType = "title") { PageTitle("Saved") }
        if (saved.status == Status.Ready && saved.articles.isNotEmpty()) {
            item(key = "lede", contentType = "lede") {
                Text(
                    "Kept until you remove them, also after the 6-month clean-up.",
                    style = text(16f),
                    color = c.ink2,
                    modifier = Modifier.padding(bottom = 14.dp),
                )
            }
        }
        articleItems(
            saved.articles,
            saved.status,
            info,
            error = saved.error,
            onRetry = { saved.load(fromScratch = true) },
            empty = Empty("Nothing saved yet", "Tap the bookmark on an article to keep it here."),
        )
    }
}
