package app.shiru.data

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** An article as the app shows it: text cleaned of HTML, the image as the server's thumbnail. */
@Immutable
data class Article(
    val id: String,
    val title: String,
    val link: String,
    /** Epoch milliseconds; null when the feed didn't say */
    val published: Long?,
    val summary: String?,
    /** Thumbnail URL (served by the API), when the feed provides an image */
    val image: String?,
    val source: String,
    /** In the Saved tab */
    val saved: Boolean,
    /** Opened, or marked read, on any device */
    val read: Boolean,
) {
    /** Ids are only unique within one source */
    val key: String get() = "$source\u001f$id"
}

/** Hidden from the lists, the same on every device */
@Immutable
@Serializable
data class Mutes(
    /** Titles with one of these are hidden from Latest and the source pages */
    val words: List<String> = emptyList(),
    /** Hidden from Latest (their own page still shows them) */
    val sources: List<String> = emptyList(),
)

/** How a feed did at the server's last refresh */
@Immutable
data class FeedStatus(
    val name: String,
    /** The last time it was fetched without errors (epoch ms) */
    val lastSuccess: Long?,
    /** Why the last fetch failed; null when it worked */
    val error: String?,
    /** How many of its articles the server has (the last 6 months) */
    val articles: Int,
)

@Immutable
data class Snapshot(
    /** When the server last fetched the feeds; null until its first fetch is done */
    val updatedAt: Long?,
    /** The same, as the server wrote it (sent back with "mark all read") */
    val updatedAtRaw: String?,
    val feeds: List<FeedStatus>,
    val articles: List<Article>,
    /** Where older articles continue; null if there are none */
    val nextCursor: String?,
    /** Null from a server (or a kept answer) from before they came along */
    val mutes: Mutes? = null,
)

/** A page of older articles, one source's articles, or search results */
@Immutable
data class Page(val articles: List<Article>, val nextCursor: String?, val total: Int)

/** An article for the reader view, with its text when the server could get it */
@Immutable
data class Readable(val article: Article, val content: Content?, val problem: String?) {
    @Immutable
    data class Content(
        /** Cleaned on the server: only formatting tags, links and images */
        val html: String,
        val byline: String?,
        /** Estimated reading time */
        val minutes: Int,
    )
}

// ---- The API's JSON ----

@Serializable
internal data class ApiArticle(
    val id: String,
    val title: String,
    val link: String,
    val published: String? = null,
    val summary: String? = null,
    val image: String? = null,
    val source: String,
    val saved: Boolean = false,
    val read: Boolean = false,
)

@Serializable
internal data class ApiFeed(
    val name: String,
    @SerialName("last_success") val lastSuccess: String? = null,
    val error: String? = null,
    val articles: Int = 0,
)

@Serializable
internal data class ApiSnapshot(
    @SerialName("updated_at") val updatedAt: String? = null,
    val feeds: List<ApiFeed> = emptyList(),
    val articles: List<ApiArticle> = emptyList(),
    @SerialName("next_cursor") val nextCursor: String? = null,
    val mutes: Mutes? = null,
)

@Serializable
internal data class ApiPage(
    val articles: List<ApiArticle>,
    @SerialName("next_cursor") val nextCursor: String? = null,
    val total: Int = 0,
)

@Serializable
internal data class ApiContent(val html: String, val byline: String? = null, val minutes: Int = 0)

@Serializable
internal data class ApiReadable(val article: ApiArticle, val content: ApiContent? = null, val problem: String? = null)

@Serializable
internal data class MarkAllResponse(val marked: Int, val stamp: String)

@Serializable
internal data class AppVersion(val versionCode: Int, val versionName: String = "")
