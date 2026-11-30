package app.shiru.data

import java.text.Normalizer
import java.util.Locale

// The web app's rules (shiru_web_react/src/lib), the same here so both agree

/** Lower case, without accents: "Élection" and "election" are the same word */
private fun plain(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT)

private val MARKS = Regex("\\p{M}+")

/**
 * Whether `article` is hidden by a mute: one of the muted words starts a word in its
 * title ("voetbal" hides "Voetbalclub wint", not "Zaalvoetbal"; several words in a row
 * hide that phrase), or, with `sources`, its source is muted.
 */
fun isMuted(article: Article, mutes: Mutes, sources: Boolean): Boolean {
    if (sources && article.source in mutes.sources) return true
    if (mutes.words.isEmpty()) return false
    val title = plain(article.title)
    return mutes.words.any { word ->
        val w = plain(word.trim())
        if (w.isEmpty()) return@any false
        var at = title.indexOf(w)
        while (at != -1) {
            if (at == 0 || !title[at - 1].isLetterOrDigit()) return@any true
            at = title.indexOf(w, at + 1)
        }
        false
    }
}

/** Published after `newSince` (since your last visit) */
fun isNew(article: Article, newSince: Long): Boolean = article.published != null && article.published > newSince

private val UNITS = listOf(
    Triple("year", "y", 60L * 60 * 24 * 365),
    Triple("month", "mo", 60L * 60 * 24 * 30),
    Triple("week", "w", 60L * 60 * 24 * 7),
    Triple("day", "d", 60L * 60 * 24),
    Triple("hour", "h", 60L * 60),
    Triple("minute", "m", 60L),
)

/** "5 minutes ago", "yesterday", "3 weeks ago"; short: "5m ago", "3w ago" (narrow screens) */
fun timeAgo(time: Long, now: Long, short: Boolean = false): String {
    val seconds = (time - now) / 1000
    for ((unit, abbreviation, size) in UNITS) {
        if (kotlin.math.abs(seconds) < size) continue
        val n = seconds / size // truncated toward zero, like the web app
        val past = n < 0
        val count = kotlin.math.abs(n)
        if (count == 1L && unit != "hour" && unit != "minute") {
            return when (unit) {
                "day" -> if (past) "yesterday" else "tomorrow"
                else -> if (past) "last $unit" else "next $unit"
            }
        }
        val amount = if (short) "$count$abbreviation" else "$count $unit${if (count == 1L) "" else "s"}"
        return if (past) "$amount ago" else "in $amount"
    }
    return "just now"
}

/** "bbc.co.uk" for https://www.bbc.co.uk/news/… */
fun site(link: String): String = try {
    java.net.URI(link).host?.removePrefix("www.") ?: "the website"
} catch (_: Exception) {
    "the website"
}

/** One line per source for the Sources page */
data class SourceSummary(
    val name: String,
    /** Articles the server has from it */
    val count: Int,
    /** The newest one's publication time */
    val latest: Long?,
    /** Set when the feed's last fetch failed: when it last worked (null: never) */
    val failing: Failing?,
) {
    data class Failing(val lastSuccess: Long?)
}

/**
 * By name. Every feed is listed, also one that never worked and so has no articles.
 * Counts come from the server; until it has sent them, the loaded articles are counted.
 */
fun summarizeSources(articles: List<Article>, feeds: List<FeedStatus>): List<SourceSummary> {
    val counts = HashMap<String, Int>()
    val latest = HashMap<String, Long>()
    for (a in articles) {
        counts[a.source] = (counts[a.source] ?: 0) + 1
        val p = a.published ?: continue
        if (p > (latest[a.source] ?: Long.MIN_VALUE)) latest[a.source] = p
    }
    val byFeed = feeds.associateBy { it.name }
    return (counts.keys + byFeed.keys).distinct().map { name ->
        val feed = byFeed[name]
        SourceSummary(
            name = name,
            count = feed?.articles?.takeIf { it > 0 } ?: counts[name] ?: 0,
            latest = latest[name],
            failing = feed?.error?.let { SourceSummary.Failing(feed.lastSuccess) },
        )
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
}

/** Lists joined in order, each article once (a newer page can overlap an older one) */
fun uniqueArticles(vararg lists: List<Article>): List<Article> {
    val seen = HashSet<String>()
    return lists.flatMap { it }.filter { seen.add(it.key) }
}
