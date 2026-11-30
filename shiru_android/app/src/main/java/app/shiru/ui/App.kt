package app.shiru.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import app.shiru.R
import app.shiru.data.Article
import app.shiru.data.Status
import app.shiru.data.Store
import app.shiru.data.timeAgo
import app.shiru.ui.components.CardInfo
import app.shiru.ui.components.Layout
import app.shiru.ui.components.LocalLayout
import app.shiru.ui.components.MaxContent
import app.shiru.ui.components.PageGutter
import app.shiru.ui.components.shadowed
import app.shiru.ui.screens.LatestScreen
import app.shiru.ui.screens.ReaderScreen
import app.shiru.ui.screens.SavedScreen
import app.shiru.ui.screens.SourceScreen
import app.shiru.ui.screens.SourcesScreen
import app.shiru.ui.theme.Icon
import app.shiru.ui.theme.Lucide
import app.shiru.ui.theme.Shiru
import app.shiru.ui.theme.ShiruTheme
import app.shiru.ui.theme.text
import kotlinx.coroutines.launch

/** What the app hands to Android: opening a link, the share sheet, the browser for a download */
class Actions(
    val openLink: (String) -> Unit,
    val share: (title: String, url: String) -> Unit,
    val download: (String) -> Unit,
)

val LocalActions = staticCompositionLocalOf { Actions({}, { _, _ -> }, {}) }

/** Room at the bottom of a list, so its end can scroll clear of the floating dock */
val DockRoom = 96.dp

@Composable
fun ShiruRoot(vm: AppViewModel, actions: Actions) {
    ShiruTheme {
        val c = Shiru.colors
        BoxWithConstraints(Modifier.fillMaxSize().background(c.paper)) {
            val layout = rememberLayout(maxWidth, maxHeight)
            val uriHandler = remember(actions) {
                object : UriHandler {
                    override fun openUri(uri: String) = actions.openLink(uri)
                }
            }
            CompositionLocalProvider(
                LocalLayout provides layout,
                LocalActions provides actions,
                LocalUriHandler provides uriHandler,
            ) {
                Screens(vm)
            }
        }
    }
}

/** Side margins from the window's size: a centred column, the whole width on a phone held sideways */
@Composable
private fun rememberLayout(width: Dp, height: Dp): Layout {
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal).asPaddingValues()
    val left = sides.calculateLeftPadding(LayoutDirection.Ltr)
    val right = sides.calculateRightPadding(LayoutDirection.Ltr)
    val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
    return remember(width, height, left, right, ltr) {
        val phoneSideways = width > height && height < 520.dp
        fun margins(column: Dp?): Pair<Dp, Dp> {
            val centred = if (column == null) 0.dp else (width - column) / 2
            val l = max(PageGutter + left, centred)
            val r = max(PageGutter + right, centred)
            return if (ltr) l to r else r to l
        }
        val list = margins(if (phoneSideways) null else MaxContent)
        val reader = margins(MaxContent)
        Layout(
            wide = width >= 768.dp,
            narrow = width < 360.dp,
            roomy = width >= 640.dp,
            listStart = list.first,
            listEnd = list.second,
            readerStart = reader.first,
            readerEnd = reader.second,
        )
    }
}

@Composable
private fun Screens(vm: AppViewModel) {
    val c = Shiru.colors
    val nav = vm.nav
    val layout = LocalLayout.current
    val scope = rememberCoroutineScope()
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }

    // The dock slides away while you scroll down a list and comes back when you scroll up
    var dockHidden by remember { mutableStateOf(false) }
    val top = nav.top
    LaunchedEffect(top) { dockHidden = false }
    val watchScrolling = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.y < -1f) dockHidden = true else if (consumed.y > 1f) dockHidden = false
                return Offset.Zero
            }
        }
    }

    val tabs: @Composable (Modifier) -> Unit = { modifier ->
        Tabs(selected = top.tab, modifier = modifier) { tab ->
            if (top.tab == tab && nav.stack.size <= 2 && top !is Screen.Reader) {
                // Tapping the tab you're on goes back to the top
                vm.listOf(top)?.let { scope.launch { it.animateScrollToItem(0) } }
            } else {
                nav.openTab(tab)
            }
        }
    }

    Box(Modifier.fillMaxSize().nestedScroll(watchScrolling)) {
        AnimatedContent(
            targetState = top,
            transitionSpec = { transition(nav.move) },
            label = "screens",
        ) { screen ->
            val header: @Composable () -> Unit = { Header(vm.store, onBrand = { nav.openTab(Tab.Latest) }, tabs = tabs) }
            when (screen) {
                Screen.Latest -> LatestScreen(vm, header)
                Screen.Sources -> SourcesScreen(vm, header)
                Screen.Saved -> SavedScreen(vm, header)
                is Screen.Source -> SourceScreen(vm, screen.name, header)
                is Screen.Reader -> ReaderScreen(vm, screen, header)
            }
        }

        // Articles scrolling up pass under the status bar's clock: this keeps paper behind it
        Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(c.paper))

        if (!layout.wide) {
            // Reading an article: no dock over the text (the reader has Back buttons)
            val hidden = dockHidden || top is Screen.Reader
            val shift by animateFloatAsState(if (hidden) 1f else 0f, tween(300), label = "dock")
            val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val density = LocalDensity.current
            if (shift < 1f) {
                tabs(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 14.dp + bottom, start = 16.dp, end = 16.dp)
                        .graphicsLayer {
                            translationY = shift * with(density) { (80.dp + bottom).toPx() }
                            alpha = 1f - shift
                        }
                        .shadowed(CircleShape, 14.dp),
                )
            }
        }
    }
}

private fun transition(move: Move): ContentTransform = when (move) {
    // An article (or a source) comes in from the right over the list, and goes back there
    Move.Push -> (slideInHorizontally(tween(260)) { it / 5 } + fadeIn(tween(200))) togetherWith fadeOut(tween(180))
    Move.Pop -> (fadeIn(tween(200)) togetherWith (slideOutHorizontally(tween(240)) { it / 5 } + fadeOut(tween(200))))
        .apply { targetContentZIndex = -1f }
    Move.Tab -> fadeIn(tween(160)) togetherWith fadeOut(tween(110))
}

/** Phones: a dock floating above the bottom edge. Wide screens: part of the header. */
@Composable
private fun Tabs(selected: Tab, modifier: Modifier, onTab: (Tab) -> Unit) {
    val c = Shiru.colors
    Row(
        modifier
            .widthIn(max = 360.dp)
            .fillMaxWidth()
            .clip(CircleShape)
            .background(c.dock)
            .padding(5.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for ((tab, icon) in listOf(Tab.Latest to Lucide.Newspaper, Tab.Sources to Lucide.Rss, Tab.Saved to Lucide.Bookmark)) {
            val on = tab == selected
            Row(
                Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(CircleShape)
                    .background(if (on) c.spot else Color.Transparent)
                    .clickable(role = Role.Tab) { onTab(tab) },
                horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val color = if (on) c.onSpot else c.dockText
                Icon(icon, color, size = 20.dp)
                Text(tab.name, style = text(14f, bold = true), color = color, maxLines = 1)
            }
        }
    }
}

/** Brand and status (and on wide screens, the tabs between them): the top of every page */
@Composable
private fun Header(store: Store, onBrand: () -> Unit, tabs: @Composable (Modifier) -> Unit) {
    val layout = LocalLayout.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = if (layout.wide) 12.dp else 14.dp, bottom = if (layout.wide) 12.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onBrand).padding(end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The pixel-art newspaper (54 × 34 art pixels) at half size, its edges kept sharp
            Image(
                ImageBitmap.imageResource(R.drawable.logo),
                contentDescription = null,
                filterQuality = FilterQuality.None,
                modifier = Modifier.size(27.dp, 17.dp),
            )
            Spacer(Modifier.width(9.dp))
            Text("Shiru", style = text(19f, lineHeight = 1.2f, bold = true).copy(letterSpacing = (-0.19).sp), color = Shiru.colors.ink)
        }
        if (layout.wide) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { tabs(Modifier) }
        } else {
            Spacer(Modifier.weight(1f))
        }
        Status(store)
    }
}

/** "Updated 5 minutes ago"; a tap has the server fetch the feeds now */
@Composable
private fun Status(store: Store) {
    val c = Shiru.colors
    val busy = store.refreshing || store.status == Status.Loading
    val (label, dot, color) = when {
        store.refreshing -> Triple("Refreshing…", c.spot, c.ink)
        store.status == Status.Loading -> Triple("Loading…", c.spot, c.ink)
        store.status == Status.Error -> Triple("Offline", c.alert, c.alert)
        store.offline -> Triple(
            store.updatedAt?.let { "Offline · updated ${timeAgo(it, System.currentTimeMillis())}" } ?: "Offline",
            c.alert,
            c.alert,
        )
        else -> Triple(store.updatedAt?.let { "Updated ${timeAgo(it, store.loadedAt)}" } ?: "", c.tone, c.ink2)
    }
    val blink = if (busy) {
        rememberInfiniteTransition(label = "blink").animateFloat(
            initialValue = 1f,
            targetValue = 0.25f,
            animationSpec = InfiniteRepeatableSpec(tween(durationMillis = 1, delayMillis = 550), RepeatMode.Reverse),
            label = "blink",
        ).value
    } else {
        1f
    }
    Row(
        Modifier
            .clip(CircleShape)
            .clickable(enabled = !busy, role = Role.Button) {
                if (store.status == Status.Error) store.reload() else store.refresh()
            }
            .padding(vertical = 6.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 8 dp; while busy, yellow in an ink ring that takes no room (the label doesn't move)
        Spacer(
            Modifier
                .size(8.dp)
                .graphicsLayer { alpha = blink }
                .drawBehind {
                    if (busy) drawCircle(c.ink, radius = 6.dp.toPx())
                    drawCircle(dot, radius = 4.dp.toPx())
                },
        )
        Text(label, style = text(13.5f), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** What article cards need from the store, as one object that changes only when that does */
@Composable
fun rememberCardInfo(vm: AppViewModel): CardInfo {
    val store = vm.store
    val nav = vm.nav
    val loadedAt = store.loadedAt
    val newSince = store.newSince
    return remember(loadedAt, newSince) {
        CardInfo(
            loadedAt = loadedAt,
            newSince = newSince,
            saved = { store.saved[it] },
            read = { store.read[it] },
            toggleSaved = { store.saved.toggle(it) },
            prefetch = { store.readables.load(it) },
            open = { article: Article -> nav.push(Screen.Reader(article.source, article.id, article, nav.top.tab)) },
        )
    }
}
