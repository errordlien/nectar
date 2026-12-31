package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.media.MediaRef
import app.nectar.core.matrix.search.MessageTarget
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoAlbumsTest {

    private fun photo(
        key: String,
        ts: Long,
        sender: String = "@a:hs",
        caption: String? = null,
        kind: AttachmentKind = AttachmentKind.Image,
        mimetype: String = "image/jpeg",
        state: SendState = SendState.Sent,
        room: String? = null,
        readBy: List<String> = emptyList(),
        reply: ReplyPreview? = null,
        isGif: Boolean = false,
    ) = TimelineEntry.Message(
        key = key, id = EventRef.Remote(key), senderId = sender, senderName = null, senderAvatarUrl = null,
        isOwn = false, timestampMillis = ts,
        body = MessageBody.Attachment(kind, "$key.jpg", caption, MediaRef.fromMxcUrl("mxc://hs/$key"), null, mimetype, 1, 1, 1, isGif),
        isEdited = false, reactions = emptyList(), sendState = state, inReplyTo = reply, readBy = readBy, roomId = room,
    )

    /** Each row as the keys it shows. */
    private fun rows(vararg entries: TimelineEntry) = PhotoAlbums.group(entries.toList()).map { e ->
        (e as? TimelineEntry.Message)?.album?.map { it.key }?.ifEmpty { null } ?: listOf(e.key)
    }

    @Test
    fun `photos and videos sent together become one row`() {
        assertEquals(
            listOf(listOf("a", "b", "c")),
            rows(photo("a", 0, caption = "Beach"), photo("b", 30_000), photo("c", 80_000, kind = AttachmentKind.Video, mimetype = "video/mp4")),
        )
    }

    @Test
    fun `a pause, another sender, another network or a divider starts a new row`() {
        assertEquals(listOf(listOf("a"), listOf("b")), rows(photo("a", 0), photo("b", 60_001)))
        assertEquals(listOf(listOf("a"), listOf("b")), rows(photo("a", 0), photo("b", 1, sender = "@b:hs")))
        assertEquals(listOf(listOf("a"), listOf("b")), rows(photo("a", 0, room = "!x"), photo("b", 1, room = "!y")))
        assertEquals(listOf(listOf("a"), listOf("r"), listOf("b")), rows(photo("a", 0), TimelineEntry.ReadMarker("r"), photo("b", 1)))
    }

    @Test
    fun `a caption or reply starts a new row`() {
        assertEquals(listOf(listOf("a", "b"), listOf("c", "d")), rows(photo("a", 0), photo("b", 1), photo("c", 2, caption = "Hi"), photo("d", 3)))
        assertEquals(listOf(listOf("a"), listOf("b")), rows(photo("a", 0), photo("b", 1, reply = ReplyPreview.unavailable("x"))))
    }

    @Test
    fun `gifs, stickers, files and failed photos stay alone`() {
        assertEquals(listOf(listOf("a"), listOf("b")), rows(photo("a", 0), photo("b", 1, mimetype = "image/gif")))
        assertEquals(listOf(listOf("a"), listOf("b")), rows(photo("a", 0, mimetype = "image/webp"), photo("b", 1, mimetype = "image/webp")))
        assertEquals(listOf(listOf("a"), listOf("b")), rows(photo("a", 0), photo("b", 1, kind = AttachmentKind.Sticker)))
        assertEquals(listOf(listOf("a"), listOf("b")), rows(photo("a", 0), photo("b", 1, kind = AttachmentKind.Video, isGif = true)))
        assertEquals(listOf(listOf("a"), listOf("b")), rows(photo("a", 0), photo("b", 1, kind = AttachmentKind.File)))
        assertEquals(listOf(listOf("a"), listOf("b"), listOf("c")), rows(photo("a", 0), photo("b", 1, state = SendState.Failed), photo("c", 2)))
    }

    @Test
    fun `the row sums up its photos`() {
        val row = PhotoAlbums.group(
            listOf(photo("a", 0, readBy = listOf("@x:hs")), photo("b", 5, state = SendState.Sending, readBy = listOf("@y:hs", "@x:hs"))),
        ).single() as TimelineEntry.Message
        assertEquals("a", row.key)
        assertEquals("b", row.latestKey)
        assertEquals(5L, row.timestampMillis)
        assertEquals(SendState.Sending, row.sendState)
        assertEquals(listOf("@y:hs", "@x:hs"), row.readBy)
    }

    @Test
    fun `any photo in a row can be found`() {
        val rows = PhotoAlbums.group(listOf(TimelineEntry.TimelineStart("s"), photo("a", 0), photo("b", 1)))
        assertEquals(1, MessageTarget("!r", "b", 1).indexIn(rows))
    }

    @Test
    fun `an album mentions you when one of its photos does`() {
        val album = PhotoAlbums.group(listOf(photo("a", 0, caption = "@you").copy(mentionsMe = true), photo("b", 1))).single()
        assertEquals(true, (album as TimelineEntry.Message).mentionsMe)
    }
}
