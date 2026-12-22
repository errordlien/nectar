package app.nectar.desktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import app.nectar.core.matrix.media.MediaRef
import app.nectar.core.matrix.search.ChatFinds
import app.nectar.core.matrix.search.ChatSearchState
import app.nectar.core.matrix.search.ChatSection
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.SendState
import app.nectar.core.matrix.timeline.TimelineEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The search and media panel, drawn off screen. */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class ChatSearchPanelTest {

    private val chat = (1..60).flatMap { i ->
        listOf(
            message("photo$i", i * 10L, attachment(AttachmentKind.Image, "photo$i.jpg")),
            message("video$i", i * 10L + 1, attachment(AttachmentKind.Video, "video$i.mp4")),
            message("links$i", i * 10L + 2, MessageBody.Text("https://a.example/$i and https://b.example/$i")),
        )
    }

    @Test
    fun `draws every section, asks for more only near the end, and closes with Esc`() {
        var state by mutableStateOf(found(ChatSection.All))
        val focus = FocusRequester()
        var more = 0
        var closed = false
        val scene = ImageComposeScene(340, 700) {
            ChatSearchContent(
                state = state,
                media = null,
                query = state.query,
                section = state.section,
                status = null,
                openMessage = null,
                focus = focus,
                onQuery = {},
                onSection = {},
                onLoadMore = { more++ },
                onLookFurther = {},
                onOpenMessage = {},
                onOpenAttachment = {},
                onClose = { closed = true },
            )
        }
        try {
            var time = 0L
            fun draw() = repeat(5) {
                time += 16_000_000
                scene.render(time).close()
            }
            ChatSection.entries.forEach { section ->
                state = found(section)
                draw()
            }
            // Polls has none, so its end is in sight.
            assertTrue(more > 0)

            more = 0
            state = found(ChatSection.Images)
            draw()
            assertEquals("60 pictures reach past the panel", 0, more)

            focus.requestFocus()
            draw()
            scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))
            assertTrue(closed)
        } finally {
            scene.close()
        }
    }

    private fun found(section: ChatSection) =
        ChatSearchState(section, items = ChatFinds.inMessages(chat, section, "", "!a:x"), searching = false)

    private fun message(name: String, at: Long, body: MessageBody) = TimelineEntry.Message(
        key = name, id = EventRef.Remote(name), senderId = "@sam:x", senderName = "Sam", senderAvatarUrl = null, isOwn = false,
        timestampMillis = at, body = body, isEdited = false, reactions = emptyList(), sendState = SendState.Sent,
    )

    private fun attachment(kind: AttachmentKind, filename: String) =
        MessageBody.Attachment(kind, filename, null, MediaRef.fromMxcUrl("mxc://a/$filename"), null, null, null, null, null)
}
