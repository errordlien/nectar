package app.nectar.ui.shared

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import app.nectar.core.matrix.search.ChatSection
import app.nectar.core.matrix.search.SearchQuery

internal val ChatSection.inWords: String
    get() = when (this) {
        ChatSection.All -> "messages"
        ChatSection.Images -> "images"
        ChatSection.Videos -> "videos"
        ChatSection.Links -> "links"
        ChatSection.Polls -> "polls"
        ChatSection.Pinned -> "pinned messages"
    }

/** The words of [query] in [text], picked out. */
@Composable
internal fun marked(text: String, query: String): AnnotatedString {
    val style = SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    return remember(text, query, style) {
        buildAnnotatedString {
            append(text)
            SearchQuery.highlights(text, query).forEach { addStyle(style, it.first, it.last + 1) }
        }
    }
}

/** Chats shown before "Show all", so messages aren't pushed off the screen. */
internal const val FEW_CHATS = 5

/** The same for what's found in Swarm. */
internal const val FEW_SWARM = 3
