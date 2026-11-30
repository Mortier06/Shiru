package app.shiru.data

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.shiru.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.security.MessageDigest

enum class Status { Loading, Error, Ready }

/** The newest articles and everything that goes with them (the web app's useArticleData) */
@Stable
class Store(private val context: Context, private val api: Api, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("shiru", Context.MODE_PRIVATE)
    private val articlesFile = File(context.filesDir, "articles.json")
    private val mutesFile = File(context.filesDir, "mutes.json")

    var status by mutableStateOf(Status.Loading); private set
    var error by mutableStateOf<String?>(null); private set
    /** The list shown is the one kept from last time: the server can't be reached now */
    var offline by mutableStateOf(false); private set
    private var newest by mutableStateOf<List<Article>>(emptyList())
    private var older by mutableStateOf<List<Article>?>(null)
    private var olderCursor by mutableStateOf<String?>(null)
    var feeds by mutableStateOf<List<FeedStatus>>(emptyList()); private set
    var updatedAt by mutableStateOf<Long?>(null); private set
    private var updatedAtRaw: String? = null
    /** When the articles arrived here; relative times are measured from this */
    var loadedAt by mutableStateOf(0L); private set
    var refreshing by mutableStateOf(false); private set
    var loadingOlder by mutableStateOf(false); private set
    var mutes by mutableStateOf(Mutes()); private set
    /** Bumped at every change made here: an answer asked for before it has older mutes */
    private var mutesChanged = 0
    /** When you last looked (before this visit); null on a first visit */
    private var lastVisit by mutableStateOf(prefs.getLong(LAST_VISIT, 0L).takeIf { it > 0 })
    /** A newer version of the app is on the server */
    var update by mutableStateOf<String?>(null); private set

    /** The newest articles, then any older ones loaded with loadOlder */
    val articles: List<Article> by derivedStateOf { older?.let { uniqueArticles(newest, it) } ?: newest }
    val hasOlder: Boolean get() = olderCursor != null
    /** Articles published after this are new (since your last visit; first visit: the last hour) */
    val newSince: Long get() = lastVisit ?: (loadedAt - HOUR)

    /** Saved or not, per article, as changed here ahead of the server's next answer */
    val saved = Flags(scope, { it.saved }) { article, on ->
        api.setSaved(article, on)
        // The server fetches and keeps the text now (and so does this phone), so a saved
        // article can be read later, offline, or after the site has taken it down
        if (on) readables.load(article)
    }
    /** Read or not, per article (opening one in the reader marks it read) */
    val read = Flags(scope, { it.read }, api::setRead)
    val readables = Readables(api, scope, File(context.cacheDir, "readable"))

    private var loadJob: Job? = null
    private var timer: Job? = null
    private var checkedForUpdate = false

    init {
        // The list from last time, at once; the server's answer follows
        scope.launch {
            val kept = withContext(Dispatchers.IO) {
                runCatching { articlesFile.readText() to mutesFile.takeIf { it.isFile }?.readText() }.getOrNull()
            } ?: return@launch
            val snapshot = runCatching { api.snapshotFrom(kept.first) }.getOrNull() ?: return@launch
            kept.second?.let { m -> runCatching { mutes = Api.json.decodeFromString<Mutes>(m) } }
            if (status != Status.Ready) apply(snapshot, fromServer = false)
        }
    }

    /** The app is on screen: fetch again, and every few minutes while it stays there */
    fun onStart() {
        val left = prefs.getLong(LAST_VISIT, 0L)
        // After a longer break, "new" moves to what was published since you left
        if (left > 0 && System.currentTimeMillis() - left > NEW_VISIT_AFTER) lastVisit = left
        load()
        timer?.cancel()
        timer = scope.launch {
            while (isActive) {
                delay(REFETCH_EVERY)
                load()
            }
        }
        if (!checkedForUpdate) checkForUpdate()
    }

    /** Leaving the app records the time */
    fun onStop() {
        timer?.cancel()
        prefs.edit().putLong(LAST_VISIT, System.currentTimeMillis()).apply()
    }

    /** Fetches the newest articles (and the mutes with them); the list stays meanwhile */
    fun load() {
        loadJob?.cancel()
        loadJob = scope.launch {
            val mutesAsked = mutesChanged
            try {
                var (snapshot, raw) = api.articles()
                // The mutes come along (from an older server: asked for separately)
                launch {
                    try {
                        takeMutes(snapshot.mutes ?: api.mutes(), mutesAsked)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e // none, or the last ones: the lists still work
                    }
                }
                // The server answers before its first fetch of the feeds is done; ask again shortly
                while (snapshot.updatedAt == null) {
                    delay(2000)
                    api.articles().let { snapshot = it.first; raw = it.second }
                }
                apply(snapshot, fromServer = true)
                keep(articlesFile, raw)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // A failed background fetch keeps the articles already on screen
                if (status == Status.Ready) {
                    offline = true
                } else {
                    status = Status.Error
                    error = describe(e)
                }
            }
        }
    }

    /** From scratch, after an error */
    fun reload() {
        status = Status.Loading
        load()
    }

    fun loadOlder() {
        val cursor = olderCursor ?: return
        if (loadingOlder) return
        loadingOlder = true
        scope.launch {
            try {
                val page = api.page(cursor = cursor)
                // Only if nothing reset the list meanwhile
                if (olderCursor == cursor) {
                    older = (older ?: emptyList()) + page.articles
                    olderCursor = page.nextCursor
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e // the button stays, so it can be tried again
            } finally {
                loadingOlder = false
            }
        }
    }

    /** The server fetches the feeds now */
    fun refresh() {
        if (refreshing) return
        refreshing = true
        scope.launch {
            try {
                val (snapshot, raw) = api.refresh()
                apply(snapshot, fromServer = true)
                keep(articlesFile, raw)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (status == Status.Ready) offline = true // the status keeps its last "Updated …"
            } finally {
                refreshing = false
            }
        }
    }

    /** Mutes from the server, unless they were changed here since they were asked for */
    private suspend fun takeMutes(fresh: Mutes, asked: Int) {
        if (mutesChanged != asked || fresh == mutes) return
        mutes = fresh
        keep(mutesFile, Api.json.encodeToString(Mutes.serializer(), fresh))
    }

    fun changeMutes(next: Mutes) {
        mutesChanged++
        mutes = next
        scope.launch {
            try {
                mutes = api.saveMutes(next) // cleaned by the server: trimmed, no repeats
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                runCatching { mutes = api.mutes() } // refused: what the server has
            }
        }
    }

    /** What "mark all read" did, and how to take it back */
    class Marked(val count: Int, val undo: () -> Unit)

    /**
     * Everything unread the server had when this list was loaded becomes read (articles
     * that arrived since stay unread). Throws when the server can't be reached.
     */
    suspend fun markAllRead(): Marked? {
        val until = updatedAtRaw ?: return null
        val unread = articles.filter { !read[it] }
        read.setLocal(unread, true) // at once; the server follows
        try {
            val done = api.markAllRead(until)
            load() // fresh from the server: older pages and other devices agree
            return Marked(done.marked) {
                read.setLocal(unread, false)
                scope.launch {
                    try {
                        api.undoMarkAll(done.stamp)
                        load()
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        read.setLocal(unread, true)
                    }
                }
            }
        } catch (e: Exception) {
            read.forget(unread)
            throw e
        }
    }

    private fun checkForUpdate() {
        scope.launch {
            try {
                val latest = api.latestApp() ?: return@launch
                checkedForUpdate = true
                update = if (latest.versionCode > BuildConfig.VERSION_CODE) latest.versionName.ifEmpty { "1.${latest.versionCode}" } else null
            } catch (e: Exception) {
                if (e is CancellationException) throw e // next start
            }
        }
    }

    /** New articles from the server. Articles that drop off the newest list stay, among
     * the older ones, once those are loaded: no gap between the two. */
    private fun apply(snapshot: Snapshot, fromServer: Boolean) {
        val keptOlder = older?.let { uniqueArticles(newest, it) }
        newest = snapshot.articles
        older = keptOlder
        if (keptOlder == null) olderCursor = snapshot.nextCursor
        feeds = snapshot.feeds
        updatedAt = snapshot.updatedAt
        updatedAtRaw = snapshot.updatedAtRaw
        loadedAt = System.currentTimeMillis()
        offline = !fromServer
        status = Status.Ready
        error = null
    }

    private suspend fun keep(file: File, text: String) = withContext(Dispatchers.IO) {
        runCatching {
            val temp = File(file.path + ".tmp")
            temp.writeText(text)
            temp.renameTo(file)
        }
    }

    companion object {
        private const val LAST_VISIT = "last-visit"
        /** Time away after which coming back to the app counts as a new visit */
        private const val NEW_VISIT_AFTER = 30 * 60 * 1000L
        private const val REFETCH_EVERY = 5 * 60 * 1000L
        private const val HOUR = 60 * 60 * 1000L
    }
}

/**
 * One yes/no per article that the user changes (saved, read), as changed here ahead of
 * the server's next answer. When telling the server fails, the change is undone here too.
 */
@Stable
class Flags(
    private val scope: CoroutineScope,
    private val original: (Article) -> Boolean,
    private val send: suspend (Article, Boolean) -> Unit,
) {
    private val changes = mutableStateMapOf<String, Boolean>()

    operator fun get(article: Article): Boolean = changes[article.key] ?: original(article)

    fun set(article: Article, on: Boolean) {
        if (get(article) == on) return
        changes[article.key] = on
        scope.launch {
            try {
                send(article, on)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Offline or refused: flip it back, so what you see is what the server has
                changes[article.key] = !on
            }
        }
    }

    fun toggle(article: Article) = set(article, !get(article))

    /** Here only: for changes the server makes itself (mark all read) */
    fun setLocal(articles: List<Article>, on: Boolean) {
        for (a in articles) if (get(a) != on) changes[a.key] = on
    }

    /** Back to what the articles themselves say */
    fun forget(articles: List<Article>) {
        for (a in articles) changes.remove(a.key)
    }
}

/**
 * Articles fetched for the reader. In memory (the last 40) for instant reopening, and on
 * disk (the last 150) so articles opened or saved before can be read offline. Loading
 * starts when a finger touches an article, while the tap is still going on.
 */
class Readables(private val api: Api, private val scope: CoroutineScope, private val dir: File) {
    private val loaded = object : LinkedHashMap<String, Deferred<Readable>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Deferred<Readable>>) = size > KEEP
    }

    @Synchronized
    fun load(article: Article): Deferred<Readable> = load(article.source, article.id)

    @Synchronized
    fun load(source: String, id: String): Deferred<Readable> {
        val key = "$source\u001f$id"
        loaded[key]?.let { if (!it.isCompleted || !it.isCancelled) return it }
        val readable = scope.async {
            val file = File(dir, sha1(key) + ".json")
            // Articles with their text don't change: what's kept is used straight away
            withContext(Dispatchers.IO) { runCatching { file.readText() }.getOrNull() }
                ?.let { kept -> runCatching { api.readableFrom(kept) }.getOrNull() }
                ?.let { return@async it }
            try {
                val (readable, raw) = api.readable(source, id)
                if (readable.content != null) withContext(Dispatchers.IO) { store(file, raw) }
                readable
            } catch (e: Exception) {
                // A failure isn't kept: "Try again" asks the server again
                synchronized(this@Readables) { loaded.remove(key) }
                throw e
            }
        }
        loaded[key] = readable
        return readable
    }

    private fun store(file: File, raw: String) = runCatching {
        dir.mkdirs()
        file.writeText(raw)
        val files = dir.listFiles() ?: return@runCatching
        if (files.size > KEEP_ON_DISK) files.sortedBy { it.lastModified() }.take(files.size - KEEP_ON_DISK).forEach { it.delete() }
    }

    private fun sha1(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val KEEP = 40
        const val KEEP_ON_DISK = 150
    }
}

/** A short explanation for an error screen */
fun describe(e: Throwable): String = when (e) {
    is UnknownHostException, is ConnectException -> "Can’t reach the Shiru server. Is this phone on its network?"
    is InterruptedIOException -> "The server took too long to answer."
    is HttpError -> e.message ?: "The server answered with an error."
    else -> e.message ?: "Something went wrong."
}
