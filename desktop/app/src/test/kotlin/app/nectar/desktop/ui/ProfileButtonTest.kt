package app.nectar.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import app.nectar.core.matrix.profiles.Profile
import app.nectar.core.matrix.profiles.ProfileEntry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** The profile menu on the rail, drawn off screen. */
@OptIn(ExperimentalComposeUiApi::class)
class ProfileButtonTest {
    private val home = ProfileEntry("main", "@me:example.org", Profile("main", "Home"), "Home", null, isCurrent = true)
    private val work = ProfileEntry("b", "@me:work.example", Profile("main", "Work", 1), "Work", null, isCurrent = false)

    @Test
    fun `opens a menu, and switches to the profile you pick`() {
        val picked = ArrayList<ProfileEntry>()
        val scene = ImageComposeScene(420, 400) {
            NectarTheme { Surface(Modifier.fillMaxSize()) { Box { ProfileButton(listOf(home, work), { picked += it }, {}, {}) } } }
        }
        try {
            var time = 0L
            fun draw(): ByteArray {
                repeat(40) {
                    time += 16_000_000
                    scene.render(time).close()
                }
                return scene.render(time).use { it.encodeToData()!!.bytes }
            }
            fun click(at: Offset) {
                scene.sendPointerEvent(PointerEventType.Press, at)
                scene.sendPointerEvent(PointerEventType.Release, at)
                draw()
            }
            draw()
            click(Offset(20f, 30f))
            System.getenv("NECTAR_SCREENSHOTS")?.let { File(it, "profile-menu.png").writeBytes(draw()) }
            // Home is on screen already; Work is the second line.
            click(Offset(120f, 140f))
            assertEquals(listOf(work), picked)
        } finally {
            scene.close()
        }
    }
}
