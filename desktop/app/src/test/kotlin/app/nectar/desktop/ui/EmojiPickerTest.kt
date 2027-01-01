package app.nectar.desktop.ui

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Surface
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import app.nectar.core.matrix.timeline.ReactionRules
import org.junit.Assert.assertEquals
import org.junit.Test

/** The reaction picker in its menu, drawn off screen. */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class EmojiPickerTest {

    @Test
    fun `opens in a menu, and Enter picks the first emoji found`() {
        assertEquals("👍", pick("thumbs up", ReactionRules.ANY))
        assertEquals("only what the network takes", "👎", pick("thumbs", ReactionRules.of(true, listOf("👎"))))
    }

    private fun pick(query: String, rules: ReactionRules): String? {
        var picked: String? = null
        val scene = ImageComposeScene(460, 480) {
            Surface { DropdownMenu(expanded = true, onDismissRequest = {}) { EmojiPicker(rules, query) { picked = it } } }
        }
        try {
            var time = 0L
            fun draw() = repeat(10) {
                time += 50_000_000
                // The emoji load on another thread.
                Thread.sleep(20)
                scene.render(time).close()
            }
            draw()
            scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown))
            return picked
        } finally {
            scene.close()
        }
    }
}
