package app.nectar.desktop.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import app.nectar.core.matrix.swarm.SwarmHit
import app.nectar.core.matrix.swarm.SwarmItem
import app.nectar.core.matrix.swarm.SwarmKind
import app.nectar.core.matrix.swarm.SwarmPart
import app.nectar.core.matrix.swarm.SwarmSearch
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What search shows from Swarm, drawn off screen. */
@OptIn(ExperimentalComposeUiApi::class)
class SwarmResultsTest {
    private val chat = SwarmItem(
        "c", SwarmKind.Chat, "Weekend away", "Trips", 1,
        listOf(SwarmPart("Where should we go?", 1, true), SwarmPart(List(80) { "Idea $it" }.joinToString("\n\n") + "\n\nStradbroke has the best beaches.", 2, false)),
    )
    private val doc = SwarmItem("d", SwarmKind.Doc, "beaches.md", "Trips", 1, listOf(SwarmPart("# Beaches\n\nNear Brisbane", 1, null)))

    @Test
    fun `a click opens what was clicked`() {
        val hits = SwarmSearch.find(listOf(chat, doc), "beach")
        assertEquals(setOf(chat, doc), hits.map { it.item }.toSet())
        var opened: SwarmHit? = null
        draw("swarm-rows", 380, 260, click = Offset(200f, 30f)) {
            Column {
                hits.forEach { SwarmHitRow(it, "beach") { opened = it } }
                SwarmOffer({}, {})
            }
        }
        assertEquals(hits.first(), opened)
    }

    @Test
    fun `a long chat opens where the words are`() {
        val hit = SwarmSearch.find(listOf(chat), "beach").single()
        var closed = false
        // The words are the last of 82 paragraphs, and only they are in the highlight colour.
        val (withWords, without) = listOf("beach", "nothing").map { q -> draw("swarm-reader-$q", 600, 400, Offset(570f, 30f)) { SwarmReader(hit, q) { closed = true } } }
        assertTrue(closed)
        assertTrue(!withWords.contentEquals(without))
    }

    private fun draw(name: String, width: Int, height: Int, click: Offset, content: @Composable () -> Unit): ByteArray {
        val scene = ImageComposeScene(width, height) { Surface { content() } }
        try {
            scene.render(0).close()
            val png = scene.render(100_000_000).use { it.encodeToData()!!.bytes }
            System.getenv("NECTAR_SHOTS")?.let { File(it, "$name.png").apply { parentFile.mkdirs() }.writeBytes(png) }
            listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release).forEachIndexed { i, type ->
                scene.sendPointerEvent(type, click, timeMillis = 200L + i * 20)
                scene.render(200_000_000L + i * 20_000_000).close()
            }
            return png
        } finally {
            scene.close()
        }
    }
}
