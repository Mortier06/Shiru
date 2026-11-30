package app.shiru.ui.reader

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/** A piece of an article, drawn natively by the reader */
@Immutable
sealed interface Block {
    data class Paragraph(val text: AnnotatedString) : Block
    data class Heading(val text: AnnotatedString, val level: Int) : Block
    data class Image(val url: String, val width: Int?, val height: Int?, val caption: AnnotatedString?) : Block
    /** One list item; `first` starts a list, `depth` is how far it's nested */
    data class Item(val marker: String, val text: AnnotatedString, val depth: Int, val first: Boolean) : Block
    data class Quote(val blocks: List<Block>) : Block
    data class Code(val text: String) : Block
    data class Table(val rows: List<List<AnnotatedString>>) : Block
    data object Rule : Block
}

/** The article as blocks, and as plain text (to see whether it starts with its description) */
class Parsed(val blocks: List<Block>, val plain: String)

/**
 * The reader view's HTML (cleaned on the server: only formatting tags, links and images)
 * as blocks. `base` (the article's address) resolves relative links and images.
 */
fun parseArticle(html: String, base: String, links: TextLinkStyles): Parsed {
    val body = Jsoup.parseBodyFragment(html, base).body()
    val blocks = mutableListOf<Block>()
    Walker(links).blocks(body, blocks)
    return Parsed(blocks, body.text())
}

private val INLINE = setOf(
    "a", "abbr", "b", "bdi", "bdo", "br", "cite", "code", "data", "del", "dfn", "em", "font", "i", "ins", "kbd",
    "label", "mark", "q", "s", "samp", "small", "span", "strike", "strong", "sub", "sup", "time", "tt", "u", "var",
    "wbr",
)

/** Not text, or not shown: left out */
private val SKIPPED = setOf(
    "script", "style", "noscript", "iframe", "video", "audio", "object", "embed", "svg", "canvas", "form", "button",
    "input", "select", "textarea", "template", "head", "title", "meta", "link", "source", "track",
)

private class Walker(private val links: TextLinkStyles) {

    /** The children of `parent` as blocks: runs of text become paragraphs */
    fun blocks(parent: Element, out: MutableList<Block>) {
        var run = Inline(links)
        fun flush() {
            run.build()?.let { out += Block.Paragraph(it) }
            run = Inline(links)
        }
        for (node in parent.childNodes()) {
            when {
                node is TextNode -> run.text(node.wholeText)
                node !is Element -> Unit
                node.normalName() in SKIPPED -> Unit
                node.normalName() == "img" -> {
                    flush()
                    image(node, null)?.let { out += it }
                }
                node.normalName() in INLINE && node.selectFirst("img, p, div, figure, ul, ol, table, blockquote") == null ->
                    run.element(node)
                else -> {
                    flush()
                    block(node, out)
                }
            }
        }
        flush()
    }

    private fun block(el: Element, out: MutableList<Block>) {
        when (val tag = el.normalName()) {
            "h1", "h2", "h3", "h4", "h5", "h6" -> inline(el)?.let { out += Block.Heading(it, tag[1].digitToInt()) }
            "ul", "ol" -> items(el, depth = 0, out)
            "blockquote" -> mutableListOf<Block>().also { blocks(el, it) }.takeIf { it.isNotEmpty() }?.let { out += Block.Quote(it) }
            "figure", "picture" -> {
                val img = el.selectFirst("img")
                val caption = el.selectFirst("figcaption")?.let { inline(it) }
                if (img != null) image(img, caption)?.let { out += it } else blocks(el, out)
            }
            "pre" -> el.wholeText().trimEnd().takeIf { it.isNotBlank() }?.let { out += Block.Code(it.trimStart('\n')) }
            "table" -> {
                val rows = el.select("tr").map { tr -> tr.children().filter { it.normalName() in setOf("td", "th") }.map { inline(it) ?: AnnotatedString("") } }
                    .filter { row -> row.any { it.isNotEmpty() } }
                if (rows.isNotEmpty()) out += Block.Table(rows)
            }
            "hr" -> out += Block.Rule
            "dt" -> inline(el)?.let { out += Block.Paragraph(AnnotatedString.Builder().apply { withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(it) } }.toAnnotatedString()) }
            "figcaption" -> inline(el)?.let { out += Block.Paragraph(it) }
            else -> blocks(el, out) // p, div, section, article, dd, ...: what's inside
        }
    }

    private fun items(list: Element, depth: Int, out: MutableList<Block>) {
        val ordered = list.normalName() == "ol"
        var number = list.attr("start").toIntOrNull() ?: 1
        var first = depth == 0
        for (li in list.children()) {
            if (li.normalName() != "li") continue
            val nested = li.children().filter { it.normalName() == "ul" || it.normalName() == "ol" }
            val run = Inline(links)
            for (node in li.childNodes()) {
                if (node in nested) continue
                when (node) {
                    is TextNode -> run.text(node.wholeText)
                    is Element -> if (node.normalName() !in SKIPPED && node.normalName() != "img") {
                        if (node.normalName() in INLINE) run.element(node) else run.children(node).also { run.newline() }
                    }
                }
            }
            run.build()?.let {
                out += Block.Item(if (ordered) "$number." else if (depth == 0) "•" else "◦", it, depth, first)
                first = false
            }
            number++
            for (n in nested) items(n, depth + 1, out)
        }
    }

    private fun image(img: Element, caption: AnnotatedString?): Block.Image? {
        val src = img.absUrl("src").ifEmpty { img.attr("src") }.trim()
        if (src.isEmpty() || !(src.startsWith("https://") || src.startsWith("http://"))) return null
        return Block.Image(
            // Fetched over https (like a browser upgrades images on an https page)
            url = if (src.startsWith("http://")) "https://" + src.removePrefix("http://") else src,
            width = img.attr("width").toIntOrNull()?.takeIf { it > 0 },
            height = img.attr("height").toIntOrNull()?.takeIf { it > 0 },
            caption = caption,
        )
    }

    private fun inline(el: Element): AnnotatedString? = Inline(links).apply { children(el) }.build()
}

/** Text with its formatting and links, white space collapsed as a browser does */
private class Inline(private val links: TextLinkStyles) {
    private val out = AnnotatedString.Builder()
    private var space = false
    private var empty = true
    private var lineStart = true

    fun text(raw: String) {
        for (ch in raw) {
            if (ch == ' ' || ch == '\n' || ch == '\t' || ch == '\r' || ch == '\u000c') {
                space = true
            } else {
                if (space && !empty && !lineStart) out.append(' ')
                space = false
                out.append(ch)
                empty = false
                lineStart = false
            }
        }
    }

    fun newline() {
        if (empty || lineStart) return
        out.append('\n')
        space = false
        lineStart = true
    }

    fun children(el: Element) {
        for (node: Node in el.childNodes()) {
            when (node) {
                is TextNode -> text(node.wholeText)
                is Element -> when {
                    node.normalName() in SKIPPED || node.normalName() == "img" -> Unit
                    node.normalName() in INLINE -> element(node)
                    // A block inside text (a <p> in a <li>): on its own line
                    else -> {
                        newline()
                        children(node)
                        newline()
                    }
                }
            }
        }
    }

    fun element(el: Element) {
        when (el.normalName()) {
            "br" -> newline()
            "a" -> {
                val href = el.absUrl("href").ifEmpty { el.attr("href") }
                if (href.startsWith("http://") || href.startsWith("https://") || href.startsWith("mailto:")) {
                    // A space before the link stays outside it
                    if (space && !empty && !lineStart) {
                        out.append(' ')
                        space = false
                    }
                    out.withLink(LinkAnnotation.Url(href, links)) { children(el) }
                } else {
                    children(el)
                }
            }
            "b", "strong" -> out.withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { children(el) }
            "i", "em", "cite", "dfn", "var" -> out.withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { children(el) }
            "code", "kbd", "samp", "tt" -> out.withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 0.88.em)) { children(el) }
            "sup" -> out.withStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.75.em)) { children(el) }
            "sub" -> out.withStyle(SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.75.em)) { children(el) }
            "s", "strike", "del" -> out.withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { children(el) }
            "q" -> {
                text("“")
                children(el)
                text("”")
            }
            else -> children(el)
        }
    }

    /** The text, without a line break at its end; null when there's none */
    fun build(): AnnotatedString? {
        if (empty) return null
        val text = out.toAnnotatedString()
        var end = text.length
        while (end > 0 && text[end - 1] == '\n') end--
        return if (end == text.length) text else text.subSequence(0, end)
    }
}
