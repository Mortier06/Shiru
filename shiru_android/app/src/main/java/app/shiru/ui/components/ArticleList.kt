package app.shiru.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.shiru.data.Article
import app.shiru.data.Status
import app.shiru.ui.theme.Shiru

/** What to show when a list has nothing in it */
class Empty(val title: String = "No articles yet", val detail: String? = null, val action: Pair<String, () -> Unit>? = null)

/** "Load more" below the list, when there are older articles */
class More(val loading: Boolean, val load: () -> Unit)

/**
 * A list of articles as items of a LazyColumn (only the cards on screen exist), or what's
 * shown instead: placeholders while loading, a message on an error or when it's empty.
 */
fun LazyListScope.articleItems(
    articles: List<Article>,
    status: Status,
    info: CardInfo,
    error: String? = null,
    onRetry: (() -> Unit)? = null,
    showSource: Boolean = true,
    empty: Empty = Empty(),
    more: More? = null,
) {
    when {
        status == Status.Loading -> {
            item(contentType = "rule") { TopRule() }
            items(6, contentType = { "skeleton" }) { SkeletonRow() }
        }
        status == Status.Error -> item(contentType = "message") {
            StatusMessage(
                "Couldn’t load articles",
                error ?: "Is the server reachable?",
                onRetry?.let { "Try again" to it },
            )
        }
        articles.isEmpty() -> item(contentType = "message") { StatusMessage(empty.title, empty.detail, empty.action) }
        else -> {
            item(contentType = "rule") { TopRule() }
            items(articles, key = { it.key }, contentType = { "article" }) { article ->
                ArticleCard(article, info, showSource)
            }
            if (more != null) {
                item(contentType = "more") {
                    Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                        SecondaryButton(
                            if (more.loading) "Loading…" else "Load more",
                            more.load,
                            Modifier.widthIn(max = 320.dp).fillMaxWidth(),
                            enabled = !more.loading,
                        )
                    }
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun TopRule() {
    Spacer(Modifier.fillMaxWidth().height(1.dp).rule(Shiru.colors.rule, top = true))
}
