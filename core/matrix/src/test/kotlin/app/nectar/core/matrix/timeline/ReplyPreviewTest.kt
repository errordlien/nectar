package app.nectar.core.matrix.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.matrix.rustcomponents.sdk.EmbeddedEventDetails
import org.matrix.rustcomponents.sdk.InReplyToDetails
import org.matrix.rustcomponents.sdk.NoHandle

class ReplyPreviewTest {

    private class Details(private val details: EmbeddedEventDetails) : InReplyToDetails(NoHandle) {
        override fun eventId() = "\$quoted"
        override fun event() = details
    }

    private fun state(details: EmbeddedEventDetails) = TimelineMapper.replyPreview(Details(details)).state

    private fun preview(state: ReplyPreview.State, text: String? = null) =
        ReplyPreview("\$quoted", "@ana:example.org".takeIf { text != null }, "Ana".takeIf { text != null }, text, state)

    private fun message(reply: ReplyPreview?) = TimelineEntry.Message(
        key = "k",
        id = EventRef.Remote("\$reply"),
        senderId = "@ben:example.org",
        senderName = "Ben",
        senderAvatarUrl = null,
        isOwn = false,
        timestampMillis = 1,
        body = MessageBody.Text("congrats!"),
        isEdited = false,
        reactions = emptyList(),
        sendState = SendState.Sent,
        inReplyTo = reply,
    )

    @Test
    fun quoteNotFetchedYetIsLoadingRatherThanUnavailable() {
        assertEquals(ReplyPreview.State.Loading, state(EmbeddedEventDetails.Unavailable))
        assertEquals(ReplyPreview.State.Loading, state(EmbeddedEventDetails.Pending))
        assertEquals(ReplyPreview.State.Unavailable, state(EmbeddedEventDetails.Error("not found")))
    }

    @Test
    fun loadedQuoteFillsInRepliesThatMissIt() {
        val loaded = mapOf("\$quoted" to preview(ReplyPreview.State.Ready, "I got the job"))
        val out = listOf(message(preview(ReplyPreview.State.Loading)), message(null)).withLoadedReplies(loaded)
        assertEquals("I got the job", (out[0] as TimelineEntry.Message).inReplyTo?.text)
        assertEquals(null, (out[1] as TimelineEntry.Message).inReplyTo)
    }

    @Test
    fun quoteTheTimelineAlreadyHasWins() {
        val current = message(preview(ReplyPreview.State.Ready, "edited text"))
        val loaded = mapOf("\$quoted" to preview(ReplyPreview.State.Ready, "original text"))
        assertSame(current, listOf(current).withLoadedReplies(loaded).single())
    }
}
