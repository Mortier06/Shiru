package app.shiru.data

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Articles from the server's whole database, page by page: one source's (`source`),
 * search results (`q`), or both.
 */
@Stable
class PagedArticles(private val api: Api, private val scope: CoroutineScope, private val source: String? = null) {
    var status by mutableStateOf(Status.Loading); private set
    var error by mutableStateOf<String?>(null); private set
    var articles by mutableStateOf<List<Article>>(emptyList()); private set
    var total by mutableStateOf(0); private set
    private var cursor by mutableStateOf<String?>(null)
    var loadingMore by mutableStateOf(false); private set
    val hasMore: Boolean get() = cursor != null

    /** The search these results are for (null: none) */
    var query: String? = null; private set
    /** Whether anything was asked of the server yet */
    private var started = false
    private var job: Job? = null

    /** Starts over for `q` (a search), unless that's already what's here */
    fun show(q: String? = null, force: Boolean = false) {
        if (started && !force && q == query && status != Status.Error) return
        started = true
        query = q
        job?.cancel()
        // Until this query's first page arrives, it's loading (not the previous query's list)
        status = Status.Loading
        articles = emptyList()
        cursor = null
        job = scope.launch {
            try {
                val page = api.page(source = source, q = q)
                articles = page.articles
                total = page.total
                cursor = page.nextCursor
                status = Status.Ready
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                error = describe(e)
                status = Status.Error
            }
        }
    }

    fun retry() = show(query, force = true)

    fun loadMore() {
        val from = cursor ?: return
        if (loadingMore) return
        loadingMore = true
        val forQuery = query
        scope.launch {
            try {
                val page = api.page(cursor = from, source = source, q = forQuery)
                if (cursor == from && query == forQuery) {
                    articles = articles + page.articles
                    cursor = page.nextCursor
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e // the button stays, so it can be tried again
            } finally {
                loadingMore = false
            }
        }
    }
}

/** The Saved tab's articles, fetched each time the tab is shown */
@Stable
class SavedArticles(private val api: Api, private val scope: CoroutineScope) {
    var status by mutableStateOf(Status.Loading); private set
    var error by mutableStateOf<String?>(null); private set
    var articles by mutableStateOf<List<Article>>(emptyList()); private set
    private var job: Job? = null

    /** An article unsaved here stays in the list until it's fetched again, so a mistaken
     * tap can be undone with a second one */
    fun load(fromScratch: Boolean = false) {
        if (fromScratch) status = Status.Loading
        job?.cancel()
        job = scope.launch {
            try {
                articles = api.saved()
                status = Status.Ready
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (status != Status.Ready) {
                    error = describe(e)
                    status = Status.Error
                }
            }
        }
    }
}
