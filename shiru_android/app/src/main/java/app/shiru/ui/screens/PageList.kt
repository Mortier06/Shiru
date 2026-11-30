package app.shiru.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.shiru.ui.DockRoom
import app.shiru.ui.components.LocalLayout

/**
 * A page: the header, then its content, scrolling as one list. Only what's on screen is
 * composed and drawn, however long the list.
 */
@Composable
fun PageList(
    state: LazyListState,
    header: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    reader: Boolean = false,
    content: LazyListScope.() -> Unit,
) {
    val layout = LocalLayout.current
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    LazyColumn(
        state = state,
        modifier = modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(
            start = if (reader) layout.readerStart else layout.listStart,
            end = if (reader) layout.readerEnd else layout.listEnd,
            top = top,
            // The end of the list scrolls clear of the floating dock (none while reading)
            bottom = bottom + when {
                layout.wide -> 40.dp
                reader -> 24.dp
                else -> DockRoom
            },
        ),
    ) {
        item(key = "header", contentType = "header") { header() }
        content()
    }
}
