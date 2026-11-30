package app.shiru.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.shiru.BuildConfig
import app.shiru.data.Article
import app.shiru.data.Status
import app.shiru.data.isMuted
import app.shiru.data.isNew
import app.shiru.ui.AppViewModel
import app.shiru.ui.LocalActions
import app.shiru.ui.LatestState
import app.shiru.ui.Tab
import app.shiru.ui.components.Empty
import app.shiru.ui.components.LocalLayout
import app.shiru.ui.components.More
import app.shiru.ui.components.Pill
import app.shiru.ui.components.TextField
import app.shiru.ui.components.Toast
import app.shiru.ui.components.articleItems
import app.shiru.ui.components.shadowed
import app.shiru.ui.rememberCardInfo
import app.shiru.ui.theme.Icon
import app.shiru.ui.theme.Lucide
import app.shiru.ui.theme.Shiru
import app.shiru.ui.theme.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

/** Searches start from this many characters */
private const val MIN_SEARCH = 2

@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)
@Composable
fun LatestScreen(vm: AppViewModel, header: @Composable () -> Unit) {
    val store = vm.store
    val state = vm.latest
    val c = Shiru.colors
    val info = rememberCardInfo(vm)
    val scope = rememberCoroutineScope()

    // Search covers everything the server has (6 months), once typing pauses
    LaunchedEffect(state) {
        snapshotFlow { state.search.text.toString().trim() }
            .debounce { if (it.isEmpty()) 0L else 300L }
            .collect { state.query = it }
    }
    val query = state.query
    val searching = query.length >= MIN_SEARCH
    LaunchedEffect(query, searching) { if (searching) state.results.show(query) }

    // Muted words and sources stay out of Latest. "Hide read" leaves out what the server
    // had as read when the list loaded, so an article read just now doesn't vanish from
    // under you: it goes at the next refresh.
    val articles = store.articles
    val mutes = store.mutes
    val notMuted = remember(articles, mutes) { articles.filter { !isMuted(it, mutes, sources = true) } }
    val hideRead = state.hideRead
    val visible = remember(notMuted, hideRead) { if (hideRead) notMuted.filter { !it.read } else notMuted }

    // Pull down from the top to fetch the feeds now
    val pull = rememberPullToRefreshState()

    Box(
        Modifier
            .fillMaxSize()
            .pullToRefresh(
                isRefreshing = store.refreshing,
                state = pull,
                enabled = !searching && store.status == Status.Ready,
                onRefresh = store::refresh,
            ),
    ) {
        PageList(state.list, header) {
            item(key = "lede", contentType = "lede") { Lede(vm, notMuted, searching, query) }
            store.update?.let { version -> item(key = "update", contentType = "update") { UpdateNote(version) } }
            item(key = "search", contentType = "search") {
                TextField(
                    state.search,
                    placeholder = "Search articles",
                    clearable = true,
                    // Closer to the toolbar under it, when there is one
                    modifier = Modifier.fillMaxWidth().padding(bottom = if (!searching && store.status == Status.Ready) 10.dp else 18.dp),
                )
            }
            if (!searching && store.status == Status.Ready) {
                item(key = "toolbar", contentType = "toolbar") {
                    Toolbar(vm, notMuted, mutedCount = articles.size - notMuted.size) {
                        scope.launch {
                            state.toast = try {
                                store.markAllRead()?.let { LatestState.Toast("Marked ${it.count} as read", it.undo) }
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                LatestState.Toast("Couldn’t reach the server", null)
                            }
                        }
                    }
                }
            }
            if (searching) {
                val results = state.results
                articleItems(
                    results.articles,
                    results.status,
                    info,
                    error = results.error,
                    onRetry = results::retry,
                    empty = Empty(
                        "Nothing matches “$query”",
                        "Every word has to appear, in the title, summary or source.",
                        "Clear search" to { state.search.clearText() },
                    ),
                    more = if (results.hasMore) More(results.loadingMore, results::loadMore) else null,
                )
            } else {
                articleItems(
                    visible,
                    store.status,
                    info,
                    error = store.error,
                    onRetry = store::reload,
                    empty = if (hideRead && notMuted.isNotEmpty()) {
                        Empty("All caught up", "Nothing unread among the newest articles.", "Show read" to { state.changeHideRead(false) })
                    } else {
                        Empty()
                    },
                    more = if (store.hasOlder) More(store.loadingOlder, store::loadOlder) else null,
                )
            }
        }

        PullIndicator(pull, store.refreshing, Modifier.align(Alignment.TopCenter))

        state.toast?.let { toast ->
            LaunchedEffect(toast) {
                delay(6000)
                if (state.toast === toast) state.toast = null
            }
            val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            Toast(
                toast.text,
                toast.undo?.let { undo ->
                    "Undo" to {
                        undo()
                        state.toast = null
                    }
                },
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = bottom + if (LocalLayout.current.wide) 24.dp else 84.dp, start = 16.dp, end = 16.dp)
                    .widthIn(max = 420.dp),
            )
        }
    }
}

/** "Newest from 6 sources, 12 new." or how many match the search */
@Composable
private fun Lede(vm: AppViewModel, notMuted: List<Article>, searching: Boolean, query: String) {
    val store = vm.store
    val c = Shiru.colors
    val results = vm.latest.results
    val bold = SpanStyle(fontWeight = FontWeight.Bold, color = c.ink)
    // New = published since your last visit, and not read yet (follows every article read)
    val newCount by remember(notMuted) {
        derivedStateOf { notMuted.count { isNew(it, store.newSince) && !store.read[it] } }
    }
    val lede = when {
        searching && results.status == Status.Ready -> buildAnnotatedString {
            withStyle(bold) { append("${results.total} ${if (results.total == 1) "article" else "articles"}") }
            append(" ${if (results.total == 1) "matches" else "match"} “$query” in the last 6 months.")
        }
        searching -> buildAnnotatedString { append("Searching the last 6 months…") }
        store.status == Status.Ready -> buildAnnotatedString {
            val sources = store.feeds.map { it.name }.toSet().size.takeIf { it > 0 }
                ?: store.articles.map { it.source }.toSet().size
            append("Newest from ")
            withStyle(bold) { append("$sources ${if (sources == 1) "source" else "sources"}") }
            if (newCount > 0) {
                append(", ")
                withStyle(SpanStyle(background = c.spot, color = c.onSpot)) { append(" $newCount new ") }
            }
            append(".")
        }
        else -> buildAnnotatedString { append(" ") }
    }
    Text(lede, style = text(16f), color = c.ink2, modifier = Modifier.padding(top = 10.dp, bottom = 14.dp))
}

/** The server has a newer build of this app: a tap downloads it (Android then offers to install it) */
@Composable
private fun UpdateNote(version: String) {
    val c = Shiru.colors
    val actions = LocalActions.current
    Row(
        Modifier
            .padding(bottom = 14.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(c.spot.copy(alpha = 0.22f))
            .border(1.5.dp, c.frame, RoundedCornerShape(6.dp))
            .clickable { actions.download(BuildConfig.SERVER.trimEnd('/') + "/android/shiru.apk") }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Lucide.Download, c.ink, size = 18.dp, stroke = 2.2f)
        Text(
            buildAnnotatedString {
                append("Shiru $version is ready. ")
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline)) { append("Download") }
            },
            style = text(14f),
            color = c.ink,
        )
    }
}

/** "40 unread · 3 muted", Hide read and Mark all read */
@Composable
private fun Toolbar(vm: AppViewModel, notMuted: List<Article>, mutedCount: Int, markAll: () -> Unit) {
    val store = vm.store
    val state = vm.latest
    val c = Shiru.colors
    val unread by remember(notMuted) { derivedStateOf { notMuted.count { !store.read[it] } } }

    FlowRow(
        Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = c.ink)) { append("$unread") }
                    append(" unread")
                    if (mutedCount > 0) append(" · ")
                },
                style = text(13.5f),
                color = c.ink2,
            )
            if (mutedCount > 0) {
                Text(
                    "$mutedCount muted",
                    style = text(13.5f).copy(textDecoration = TextDecoration.Underline),
                    color = c.ink2,
                    modifier = Modifier.clickable {
                        vm.sources.showMuted = true
                        vm.nav.openTab(Tab.Sources)
                    },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Pill("Hide read", { state.changeHideRead(!state.hideRead) }, on = state.hideRead)
            Pill("Mark all read", markAll, enabled = unread > 0)
        }
    }
}

/**
 * Follows the finger down from above the top, turns yellow when letting go will refresh,
 * and spins while the feeds are fetched
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PullIndicator(state: PullToRefreshState, refreshing: Boolean, modifier: Modifier) {
    val c = Shiru.colors
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val fraction = state.distanceFraction
    if (fraction <= 0f && !refreshing) return
    val armed = fraction >= 1f && !refreshing
    val spin = if (refreshing) {
        rememberInfiniteTransition(label = "spin").animateFloat(
            0f,
            360f,
            infiniteRepeatable(tween(800, easing = LinearEasing), RepeatMode.Restart),
            label = "spin",
        ).value
    } else {
        fraction * 240f
    }
    Box(
        modifier
            .padding(top = top + 6.dp)
            .graphicsLayer {
                val pulled = fraction * 80.dp.toPx()
                translationY = if (refreshing) 10.dp.toPx() else minOf(pulled * 0.6f, 56.dp.toPx()) - 56.dp.toPx()
                alpha = if (refreshing) 1f else minOf(1f, fraction * 2f)
            }
            .size(40.dp)
            .shadowed(CircleShape, 6.dp)
            .background(if (armed) c.spot else c.dock, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Lucide.RefreshCw,
            if (armed) c.onSpot else c.dockText,
            Modifier.graphicsLayer { rotationZ = spin },
            size = 20.dp,
            stroke = 2.2f,
        )
    }
}
