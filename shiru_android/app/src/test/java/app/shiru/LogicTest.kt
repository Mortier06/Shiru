package app.shiru

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import app.shiru.data.Article
import app.shiru.data.FeedStatus
import app.shiru.data.Mutes
import app.shiru.data.isMuted
import app.shiru.data.parseTime
import app.shiru.data.plainText
import app.shiru.data.site
import app.shiru.data.summarizeSources
import app.shiru.data.timeAgo
import app.shiru.data.uniqueArticles
import app.shiru.ui.reader.Block
import app.shiru.ui.reader.parseArticle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    private fun article(title: String, source: String = "VRT NWS", id: String = title, published: Long? = null) =
        Article(id, title, "https://example.com/$id", published, null, null, source, saved = false, read = false)

    @Test
    fun aMutedWordHidesTitlesWithAWordStartingWithIt() {
        val mutes = Mutes(words = listOf("voetbal"))
        assertTrue(isMuted(article("Voetbalclub wint de beker"), mutes, sources = true))
        assertTrue(isMuted(article("Na het voetbal: feest"), mutes, sources = true))
        assertFalse(isMuted(article("Zaalvoetbal in Gent"), mutes, sources = true))
    }

    @Test
    fun accentsAndCaseDontMatter() {
        assertTrue(isMuted(article("Élection présidentielle"), Mutes(words = listOf("election")), sources = true))
        assertTrue(isMuted(article("The election"), Mutes(words = listOf("ÉLECTION")), sources = true))
    }

    @Test
    fun severalWordsHideThatPhraseOnly() {
        val mutes = Mutes(words = listOf("donald trump"))
        assertTrue(isMuted(article("What Donald Trump said"), mutes, sources = true))
        assertFalse(isMuted(article("Donald Duck meets Trump"), mutes, sources = true))
    }

    @Test
    fun aMutedSourceIsHiddenOnlyWhereSourcesCount() {
        val mutes = Mutes(sources = listOf("BBC"))
        assertTrue(isMuted(article("Anything", source = "BBC"), mutes, sources = true))
        assertFalse(isMuted(article("Anything", source = "BBC"), mutes, sources = false))
        assertFalse(isMuted(article("Anything", source = "VRT NWS"), Mutes(words = listOf("  ")), sources = true))
    }

    @Test
    fun relativeTimesReadLikeTheWebApp() {
        val now = 1_000_000_000_000L
        val minute = 60_000L
        assertEquals("just now", timeAgo(now - 30_000, now))
        assertEquals("1 minute ago", timeAgo(now - minute, now))
        assertEquals("5 minutes ago", timeAgo(now - 5 * minute, now))
        assertEquals("5m ago", timeAgo(now - 5 * minute, now, short = true))
        assertEquals("3 hours ago", timeAgo(now - 3 * 60 * minute, now))
        assertEquals("yesterday", timeAgo(now - 30 * 60 * minute, now))
        assertEquals("2 days ago", timeAgo(now - 50 * 60 * minute, now))
        assertEquals("last week", timeAgo(now - 8 * 24 * 60 * minute, now))
        assertEquals("in 5 minutes", timeAgo(now + 5 * minute, now))
    }

    @Test
    fun feedTextLosesTagsAndEntities() {
        assertEquals("Tom & Jerry", plainText("Tom &amp; Jerry"))
        assertEquals("Bold and plain", plainText("<b>Bold</b> and <i>plain</i>"))
        assertEquals("Just text", plainText("  Just text "))
    }

    @Test
    fun theServersTimesAreRead() {
        assertEquals(1_796_056_227_348L, parseTime("2026-11-30T16:30:27.348247115Z"))
        assertEquals(1_796_055_740_000L, parseTime("2026-11-30T16:22:20Z"))
        assertEquals(1_796_052_140_000L, parseTime("2026-11-30T16:22:20+01:00"))
        assertNull(parseTime("yesterday"))
        assertNull(parseTime(null))
    }

    @Test
    fun everyFeedIsListedWithTheServersCounts() {
        val sources = summarizeSources(
            listOf(article("a", "BBC", published = 5), article("b", "BBC", published = 9), article("c", "VRT NWS")),
            listOf(
                FeedStatus("BBC", lastSuccess = 1, error = null, articles = 40),
                FeedStatus("Broken", lastSuccess = null, error = "404", articles = 0),
            ),
        )
        assertEquals(listOf("BBC", "Broken", "VRT NWS"), sources.map { it.name })
        assertEquals(40, sources[0].count)
        assertEquals(9L, sources[0].latest)
        assertEquals(null, sources[1].failing?.lastSuccess)
        assertTrue(sources[1].failing != null)
        assertEquals(1, sources[2].count)
    }

    @Test
    fun joinedListsHoldEachArticleOnce() {
        val a = article("a")
        val b = article("b")
        assertEquals(listOf(a, b), uniqueArticles(listOf(a), listOf(a, b)))
    }

    @Test
    fun siteNamesDropWww() {
        assertEquals("bbc.co.uk", site("https://www.bbc.co.uk/news/articles/c1"))
        assertEquals("the website", site("not a link"))
    }

    private val links = TextLinkStyles()

    @Test
    fun articleHtmlBecomesBlocks() {
        val parsed = parseArticle(
            """
            <p>First   paragraph with <a href="/more">a link</a>
               and <b>bold</b>.</p>
            <h2>A heading</h2>
            <figure><img src="http://cdn.example.com/a.jpg" width="800" height="400"><figcaption>The caption</figcaption></figure>
            <ul><li>One</li><li>Two<ul><li>Inner</li></ul></li></ul>
            <blockquote><p>Quoted</p></blockquote>
            <pre>code  here</pre>
            <script>alert(1)</script>
            """.trimIndent(),
            base = "https://news.example.com/story/1",
            links = links,
        )
        val blocks = parsed.blocks
        val first = blocks[0] as Block.Paragraph
        assertEquals("First paragraph with a link and bold.", first.text.text)
        val link = first.text.getLinkAnnotations(0, first.text.length).single().item as LinkAnnotation.Url
        assertEquals("https://news.example.com/more", link.url)
        assertEquals("A heading", (blocks[1] as Block.Heading).text.text)
        val image = blocks[2] as Block.Image
        assertEquals("https://cdn.example.com/a.jpg", image.url) // upgraded to https
        assertEquals(800, image.width)
        assertEquals("The caption", image.caption?.text)
        val items = blocks.filterIsInstance<Block.Item>()
        assertEquals(listOf("One", "Two", "Inner"), items.map { it.text.text })
        assertEquals(listOf(0, 0, 1), items.map { it.depth })
        assertTrue(items[0].first)
        assertEquals("Quoted", ((blocks.single { it is Block.Quote } as Block.Quote).blocks[0] as Block.Paragraph).text.text)
        assertEquals("code  here", (blocks.single { it is Block.Code } as Block.Code).text)
        assertFalse(parsed.plain.contains("alert"))
    }

    @Test
    fun textAroundAnImageStaysInOrder() {
        val blocks = parseArticle(
            "<p>Before<br>next line <img src=\"https://x.com/i.png\"> after</p><p></p><div>  </div>",
            "https://x.com/",
            links,
        ).blocks
        assertEquals(3, blocks.size)
        assertEquals("Before\nnext line", (blocks[0] as Block.Paragraph).text.text)
        assertTrue(blocks[1] is Block.Image)
        assertEquals("after", (blocks[2] as Block.Paragraph).text.text)
    }
}
