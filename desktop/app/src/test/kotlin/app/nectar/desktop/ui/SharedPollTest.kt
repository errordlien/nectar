package app.nectar.desktop.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.PollOption
import app.nectar.ui.shared.PollContent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** The poll bubble both apps show, drawn off screen and voted in. */
@OptIn(ExperimentalComposeUiApi::class)
class SharedPollTest {
    private val poll = MessageBody.Poll(
        question = "Lunch on Saturday?",
        isAnonymous = false,
        maxSelections = 1,
        options = listOf(PollOption("y", "Yes", votes = 0, votedByMe = false), PollOption("n", "No", votes = 0, votedByMe = false)),
        voterCount = 0,
        isEnded = false,
    )

    /** Draws [poll] and clicks down its left side, one row at a time, returning what was voted. */
    private fun clickThrough(canVote: Boolean): List<List<String>> {
        val votes = ArrayList<List<String>>()
        val scene = ImageComposeScene(300, 300) {
            NectarTheme { Surface(Modifier.fillMaxSize()) { PollContent(poll, Color.Black, canVote, { votes += it }, null) } }
        }
        try {
            var time = 0L
            fun draw(): ByteArray {
                repeat(20) {
                    time += 16_000_000
                    scene.render(time).close()
                }
                return scene.render(time).use { it.encodeToData()!!.bytes }
            }
            val picture = draw()
            System.getenv("NECTAR_SCREENSHOTS")?.let { File(it, "poll.png").writeBytes(picture) }
            for (y in 10..290 step 20) {
                scene.sendPointerEvent(PointerEventType.Press, Offset(100f, y.toFloat()))
                scene.sendPointerEvent(PointerEventType.Release, Offset(100f, y.toFloat()))
                draw()
            }
        } finally {
            scene.close()
        }
        return votes
    }

    @Test
    fun `each answer can be tapped`() {
        assertEquals(listOf(listOf("y"), listOf("n")), clickThrough(canVote = true).distinct())
    }

    @Test
    fun `nothing is sent when you can't vote`() {
        assertEquals(emptyList<List<String>>(), clickThrough(canVote = false))
    }
}
