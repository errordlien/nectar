package app.nectar.core.matrix.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GifVideosTest {

    private fun video(info: String) = """{"type":"m.room.message","content":{"msgtype":"m.video","body":"a.mp4","info":$info}}"""

    @Test
    fun `a bridge's note marks a video as a GIF`() {
        assertTrue(GifVideos.isGif(video("""{"mimetype":"video/mp4","fi.mau.gif":true}""")))
        assertTrue(GifVideos.isGif(video("""{"fi.mau.loop":true,"fi.mau.autoplay":true}""")))
    }

    @Test
    fun `other videos aren't GIFs`() {
        assertFalse(GifVideos.isGif(video("""{"mimetype":"video/mp4"}""")))
        assertFalse(GifVideos.isGif(video("""{"fi.mau.gif":false,"fi.mau.loop":true}""")))
        assertFalse(GifVideos.isGif("""{"content":{"msgtype":"m.video"}}"""))
        assertFalse(GifVideos.isGif("{}"))
    }
}
