package app.shiru.data

import app.shiru.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.IOException
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** An error answer from the server; `status` tells e.g. 404 (no such article) apart */
class HttpError(val status: Int) : IOException("Server responded with $status")

/** The Shiru server's API: the same calls the web app makes. */
class Api(private val client: OkHttpClient, server: String = BuildConfig.SERVER) {
    private val base = server.trimEnd('/').toHttpUrl()

    /** GET /articles; also the JSON as it came, to keep for the next start */
    suspend fun articles(): Pair<Snapshot, String> = get(url("articles")).let { snapshotFrom(it) to it }

    /** POST /refresh: the server fetches the feeds now (at most every 30 s) */
    suspend fun refresh(): Pair<Snapshot, String> = send("POST", url("refresh"), null).let { snapshotFrom(it) to it }

    /** GET /articles/page: older articles, one source's, or search results (newest first) */
    suspend fun page(cursor: String? = null, source: String? = null, q: String? = null, limit: Int = 50): Page {
        val url = url("articles", "page").newBuilder().apply {
            cursor?.let { addQueryParameter("cursor", it) }
            source?.let { addQueryParameter("source", it) }
            q?.let { addQueryParameter("q", it) }
            addQueryParameter("limit", limit.toString())
        }.build()
        val page = json.decodeFromString<ApiPage>(get(url))
        return withContext(Dispatchers.Default) {
            Page(page.articles.map { it.clean() }, page.nextCursor, page.total)
        }
    }

    /** GET /articles/saved: most recently saved first */
    suspend fun saved(): List<Article> {
        val body = get(url("articles", "saved"))
        return withContext(Dispatchers.Default) { json.decodeFromString<List<ApiArticle>>(body).map { it.clean() } }
    }

    suspend fun setSaved(article: Article, saved: Boolean) {
        send("PUT", url("articles", "saved"), """{"source":${q(article.source)},"id":${q(article.id)},"saved":$saved}""")
    }

    suspend fun setRead(article: Article, read: Boolean) {
        send("PUT", url("articles", "seen"), """{"source":${q(article.source)},"id":${q(article.id)},"read":$read}""")
    }

    /** Everything unread the server had at `until` (the list's updated_at) becomes read */
    internal suspend fun markAllRead(until: String): MarkAllResponse =
        json.decodeFromString(send("POST", url("articles", "seen", "all"), """{"until":${q(until)}}"""))

    suspend fun undoMarkAll(stamp: String) {
        send("POST", url("articles", "seen", "undo"), """{"stamp":${q(stamp)}}""")
    }

    suspend fun mutes(): Mutes = json.decodeFromString(get(url("articles", "mutes")))

    /** Replaces them; answers with them cleaned (trimmed, no repeats) */
    suspend fun saveMutes(mutes: Mutes): Mutes =
        json.decodeFromString(send("PUT", url("articles", "mutes"), json.encodeToString(mutes)))

    /** GET /articles/read: the server fetches the article's page the first time, then keeps it */
    suspend fun readable(source: String, id: String): Pair<Readable, String> {
        val url = url("articles", "read").newBuilder()
            .addQueryParameter("source", source)
            .addQueryParameter("id", id)
            .build()
        val body = get(url)
        return readableFrom(body) to body
    }

    /** The newest app on the server (/android/version.json); null when there's none */
    internal suspend fun latestApp(): AppVersion? = try {
        json.decodeFromString<AppVersion>(get(url("android", "version.json")))
    } catch (_: HttpError) {
        null
    }

    internal suspend fun snapshotFrom(body: String): Snapshot = withContext(Dispatchers.Default) {
        val data = json.decodeFromString<ApiSnapshot>(body)
        Snapshot(
            updatedAt = parseTime(data.updatedAt),
            updatedAtRaw = data.updatedAt,
            feeds = data.feeds.map { FeedStatus(it.name, parseTime(it.lastSuccess), it.error, it.articles) },
            articles = data.articles.map { it.clean() },
            nextCursor = data.nextCursor,
            mutes = data.mutes,
        )
    }

    internal suspend fun readableFrom(body: String): Readable = withContext(Dispatchers.Default) {
        val data = json.decodeFromString<ApiReadable>(body)
        Readable(
            article = data.article.clean(),
            content = data.content?.let { Readable.Content(it.html, it.byline, it.minutes) },
            problem = data.problem,
        )
    }

    /** Feeds send text with HTML entities (&amp;) and sometimes tags; cleaned once, here */
    private fun ApiArticle.clean() = Article(
        id = id,
        title = plainText(title),
        link = link,
        published = parseTime(published),
        summary = summary?.let(::plainText)?.takeIf { it.isNotEmpty() },
        // The API shrinks the feed's original (often 1200px, 300 KB) to a small JPEG
        image = image?.let { url("thumb").newBuilder().addQueryParameter("url", it).build().toString() },
        source = source,
        saved = saved,
        read = read,
    )

    private fun url(vararg segments: String): HttpUrl =
        base.newBuilder().apply { segments.forEach { addPathSegment(it) } }.build()

    private suspend fun get(url: HttpUrl): String = call(Request.Builder().url(url).build())

    private suspend fun send(method: String, url: HttpUrl, body: String?): String {
        val requestBody = (body ?: "").toRequestBody(JSON)
        return call(Request.Builder().url(url).method(method, requestBody).build())
    }

    /** One request, cancelled with the coroutine that waits for it */
    private suspend fun call(request: Request): String {
        val response = client.newCall(request).await()
        return response.use {
            if (!it.isSuccessful) throw HttpError(it.code)
            withContext(Dispatchers.IO) { it.body.string() }
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()

        internal val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            explicitNulls = false
        }

        private fun q(text: String) = json.encodeToString(text)
    }
}

suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) = continuation.resume(response) { _, value, _ ->
            value.close()
        }

        override fun onFailure(call: Call, e: IOException) {
            if (!continuation.isCancelled) continuation.resumeWithException(e)
        }
    })
    continuation.invokeOnCancellation { runCatching { cancel() } }
}

/** A client for the API and the images: answers within 20 s, or it has failed */
fun httpClient(): OkHttpClient = OkHttpClient.Builder()
    // Long enough for the server to fetch a slow article page the first time (up to 10 s).
    // On a connection that hangs instead of failing, the app shows "Try again" instead of
    // loading forever.
    .callTimeout(20, TimeUnit.SECONDS)
    .connectTimeout(8, TimeUnit.SECONDS)
    .build()

/** Plain text from feed text that may hold tags and entities (never runs anything) */
fun plainText(html: String): String = when {
    '<' in html -> Jsoup.parseBodyFragment(html).text()
    '&' in html -> Parser.unescapeEntities(html, false).trim()
    else -> html.trim()
}

/** An ISO 8601 time as epoch milliseconds */
fun parseTime(iso: String?): Long? {
    if (iso.isNullOrEmpty()) return null
    return try {
        Instant.parse(iso).toEpochMilli()
    } catch (_: Exception) {
        try {
            OffsetDateTime.parse(iso).toInstant().toEpochMilli()
        } catch (_: Exception) {
            null
        }
    }
}
