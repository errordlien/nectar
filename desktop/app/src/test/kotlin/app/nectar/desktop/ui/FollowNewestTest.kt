package app.nectar.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.SendState
import app.nectar.core.matrix.timeline.TimelineEntry
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where a chat is scrolled to when messages come and go, laid out off screen. */
@OptIn(ExperimentalComposeUiApi::class)
class FollowNewestTest {
    private var entries by mutableStateOf<List<TimelineEntry>>((1..50).map { received("m$it") })
    private val state = LazyListState()

    @Test
    fun `sending goes to the bottom, from anywhere in the chat`() = shown { draw ->
        state.requestScrollToItem(20)
        draw()
        assertEquals("m30", newestOnScreen())

        entries = entries + sending("mine")
        draw()
        assertEquals("mine", newestOnScreen())

        // The server has it now: nothing new to go to.
        state.requestScrollToItem(20)
        draw()
        val reading = newestOnScreen()
        entries = entries.dropLast(1) + received("mine", own = true)
        draw()
        assertEquals(reading, newestOnScreen())
    }

    @Test
    fun `a new message shows when you're at the bottom`() = shown { draw ->
        entries = entries + received("new")
        draw()
        assertEquals("new", newestOnScreen())
    }

    @Test
    fun `a new message doesn't move you when you've scrolled up`() = shown { draw ->
        state.requestScrollToItem(20)
        draw()
        entries = entries + received("new")
        draw()
        assertEquals("m30", newestOnScreen())
        // Nor do older messages loading in above.
        entries = listOf(received("older")) + entries
        draw()
        assertEquals("m30", newestOnScreen())
    }

    private fun newestOnScreen() = entries.asReversed()[state.firstVisibleItemIndex].key

    private fun shown(test: (draw: () -> Unit) -> Unit) {
        val scene = ImageComposeScene(300, 200) {
            FollowNewest(state, entries)
            LazyColumn(state = state, reverseLayout = true) {
                items(entries.asReversed(), key = { it.key }) { Box(Modifier.fillMaxWidth().height(40.dp)) }
            }
        }
        try {
            var time = 0L
            val draw = {
                repeat(5) {
                    time += 16_000_000
                    scene.render(time).close()
                }
            }
            draw()
            test(draw)
        } finally {
            scene.close()
        }
    }

    private fun sending(key: String) = message(key, EventRef.Local(key), own = true, SendState.Sending)

    private fun received(key: String, own: Boolean = false) = message(key, EventRef.Remote("\$$key"), own, SendState.Sent)

    private fun message(key: String, id: EventRef, own: Boolean, sendState: SendState) = TimelineEntry.Message(
        key = key,
        id = id,
        senderId = if (own) "@me:a" else "@a:a",
        senderName = null,
        senderAvatarUrl = null,
        isOwn = own,
        timestampMillis = 0,
        body = MessageBody.Text(key),
        isEdited = false,
        reactions = emptyList(),
        sendState = sendState,
    )
}
