package app.nectar.desktop.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.TimelineEntry

/**
 * Keeps a chat (a reverse-layout list, oldest of [entries] first) at its
 * newest message: always after you send something, and for other people's
 * messages when you were at the bottom already. A list with keys holds on to
 * the row it was showing instead, which leaves every new one below the edge.
 */
@Composable
internal fun FollowNewest(listState: LazyListState, entries: List<TimelineEntry>) {
    val seen = remember(listState) { SeenEntries() }
    // After the new rows are in, but before the list is laid out with them, so
    // the position is still the old one and nothing flickers.
    SideEffect {
        val sent = seen.update(entries) ?: return@SideEffect
        if (sent || !listState.canScrollBackward) listState.requestScrollToItem(0)
    }
}

/** What the list last showed. Not state: nothing is drawn from it. */
private class SeenEntries {
    private var entries: List<TimelineEntry>? = null
    private var sending = emptySet<String>()

    /** Null when nothing changed; otherwise whether a message of yours was just sent from here. */
    fun update(now: List<TimelineEntry>): Boolean? {
        if (now === entries) return null
        val first = entries == null
        entries = now
        // On its way out, so sent from this app: the server hasn't given it an id yet.
        val before = sending
        sending = now.mapNotNullTo(HashSet()) { e -> e.key.takeIf { e is TimelineEntry.Message && e.isOwn && e.id is EventRef.Local } }
        return !first && sending.any { it !in before }
    }
}
