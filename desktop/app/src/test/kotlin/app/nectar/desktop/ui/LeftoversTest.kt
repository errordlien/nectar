package app.nectar.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.honeycomb.LeftoverAccount
import app.nectar.core.matrix.honeycomb.LeftoverChat
import app.nectar.core.matrix.honeycomb.Leftovers
import app.nectar.core.matrix.rooms.RoomSummary
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** Picking which old chats go, drawn off screen. */
@OptIn(ExperimentalComposeUiApi::class)
class LeftoversTest {
    private val chats = listOf("Sam" to true, "0400 000 001" to false, "Parcel updates" to true).mapIndexed { i, (name, current) ->
        LeftoverChat(
            RoomSummary(
                roomId = "!$i", name = name, avatarUrl = null, isDirect = true, isInvite = false, isFavourite = false,
                heroIds = emptyList(), lastMessage = null, lastMessageSender = null, lastMessageTimestampMillis = 1_764_600_000_000 - i * 86_400_000L,
                unreadMessages = 0, unreadMentions = 0, isMarkedUnread = false,
            ),
            current,
        )
    }

    @Test
    fun `a click takes one chat out of what's removed`() {
        var picked = chats.toSet()
        draw("leftovers-pick", 500, 420, Offset(200f, 80f)) { LeftoverPicker(chats, picked, { picked = it }) {} }
        assertEquals(chats.drop(1).toSet(), picked)
        draw("leftovers-all", 500, 420, Offset(200f, 24f)) { LeftoverPicker(chats, picked, { picked = it }) {} }
        assertEquals(chats.toSet(), picked)
    }

    @Test
    fun `a click opens an account`() {
        val account = LeftoverAccount("k", "Google Messages", "1234", chats, emptyList(), null)
        val doubtful = account.copy(key = "d", loginId = null, doubt = LeftoverAccount.Doubt.UnknownAccount)
        var opened: LeftoverAccount? = null
        draw("leftovers-accounts", 520, 460, Offset(200f, 110f)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { LeftoverAccounts(Leftovers(listOf(account, doubtful), listOf("Signal"), 2)) { opened = it } }
        }
        assertEquals(account, opened)
    }

    private fun draw(name: String, width: Int, height: Int, click: Offset, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(width, height) { Surface { content() } }
        try {
            scene.render(0).close()
            val png = scene.render(100_000_000).use { it.encodeToData()!!.bytes }
            System.getenv("NECTAR_SHOTS")?.let { File(it, "$name.png").apply { parentFile.mkdirs() }.writeBytes(png) }
            listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release).forEachIndexed { i, type ->
                scene.sendPointerEvent(type, click, timeMillis = 200L + i * 20)
                scene.render(200_000_000L + i * 20_000_000).close()
            }
        } finally {
            scene.close()
        }
    }
}
