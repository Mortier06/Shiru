package app.shiru.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.shiru.ShiruApp
import app.shiru.data.Api
import app.shiru.data.Article
import app.shiru.data.PagedArticles
import app.shiru.data.SavedArticles
import app.shiru.data.Store

enum class Tab { Latest, Sources, Saved }

@Immutable
sealed interface Screen {
    val tab: Tab

    data object Latest : Screen {
        override val tab = Tab.Latest
    }

    data object Sources : Screen {
        override val tab = Tab.Sources
    }

    data object Saved : Screen {
        override val tab = Tab.Saved
    }

    data class Source(val name: String) : Screen {
        override val tab = Tab.Sources
    }

    /** An article in the reader; `article` (from the list) shows its title at once */
    data class Reader(val source: String, val id: String, val article: Article?, override val tab: Tab) : Screen
}

/** How the last move went, for the animation between screens */
enum class Move { Push, Pop, Tab }

/** Where you are: a stack of screens, Latest at the bottom */
@Stable
class Navigator {
    val stack = mutableStateListOf<Screen>(Screen.Latest)
    var move by mutableStateOf(Move.Tab); private set
    val top: Screen get() = stack.last()

    fun push(screen: Screen) {
        move = Move.Push
        stack.add(screen)
    }

    /** False when there's nowhere to go back to (the app closes) */
    fun pop(): Boolean {
        if (stack.size <= 1) return false
        move = Move.Pop
        stack.removeAt(stack.lastIndex)
        return true
    }

    /** A tab's first screen; Latest is under the others, so Back from them goes there */
    fun openTab(tab: Tab) {
        move = Move.Tab
        val root = when (tab) {
            Tab.Latest -> Screen.Latest
            Tab.Sources -> Screen.Sources
            Tab.Saved -> Screen.Saved
        }
        stack.clear()
        stack.add(Screen.Latest)
        if (root != Screen.Latest) stack.add(root)
    }
}

/** Latest's own state: kept while you're elsewhere, so it's as you left it */
@Stable
class LatestState(api: Api, scope: kotlinx.coroutines.CoroutineScope, private val context: Context) {
    val list = LazyListState()
    val search = TextFieldState()
    /** What's searched for: the search box's text, once typing pauses */
    var query by mutableStateOf("")
    val results = PagedArticles(api, scope)
    var hideRead by mutableStateOf(prefs().getBoolean("hide-read", false))
        private set
    var toast by mutableStateOf<Toast?>(null)

    fun changeHideRead(on: Boolean) {
        hideRead = on
        prefs().edit().putBoolean("hide-read", on).apply()
    }

    private fun prefs() = context.getSharedPreferences("shiru", Context.MODE_PRIVATE)

    class Toast(val text: String, val undo: (() -> Unit)?)
}

@Stable
class SourcesState {
    val list = LazyListState()
    val word = TextFieldState()
    /** Opened from Latest's "3 muted": scroll down to the muted words */
    var showMuted by mutableStateOf(false)
}

@Stable
class SourceState(val articles: PagedArticles) {
    val list = LazyListState()
}

@Stable
class SavedState(val articles: SavedArticles) {
    val list = LazyListState()
}

/** Everything the app keeps while it runs, past screen rotations */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    val api = Api((app as ShiruApp).http)
    val store = Store(app, api, viewModelScope)
    val nav = Navigator()
    val latest = LatestState(api, viewModelScope, app)
    val sources = SourcesState()
    val saved = SavedState(SavedArticles(api, viewModelScope))
    private val sourcePages = HashMap<String, SourceState>()

    fun source(name: String): SourceState =
        sourcePages.getOrPut(name) { SourceState(PagedArticles(api, viewModelScope, source = name)) }

    /** The list a tab shows first, to scroll back to the top when its tab is tapped again */
    fun listOf(screen: Screen): LazyListState? = when (screen) {
        Screen.Latest -> latest.list
        Screen.Sources -> sources.list
        Screen.Saved -> saved.list
        is Screen.Source -> source(screen.name).list
        is Screen.Reader -> null
    }
}
