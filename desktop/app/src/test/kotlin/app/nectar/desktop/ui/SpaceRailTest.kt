package app.nectar.desktop.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.spaces.Space
import app.nectar.core.matrix.spaces.SpaceTree
import java.io.File
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Test

/** The whole rail with networks and spaces, drawn off screen. */
@OptIn(ExperimentalComposeUiApi::class)
class SpaceRailTest {
    private val networks = listOf(Network.Matrix, Network.WhatsApp, Network.Signal, Network.Telegram)

    private fun account(network: Network, login: String, vararg groups: Space) = Space(
        "${network.label}-$login", "${network.label} ($login)", null, emptySet(), groups.toList(),
        fromBridge = true, network = network, account = "bot|$login",
    )

    private val club = Space("club", "Cycling club", null, emptySet(), fromBridge = true, network = Network.WhatsApp)
    private val spaces = listOf(
        Space("family", "Family", null, emptySet(), canEdit = true),
        Space("work", "Work", null, emptySet(), canEdit = true),
        account(Network.Signal, "+61 400 000 000"),
        account(Network.Telegram, "me"),
        account(Network.WhatsApp, "+61 400 000 000", club),
    )

    /** Draws the rail and returns how many square space buttons it has. */
    private fun draw(name: String, spaces: List<Space>, network: Network?, picked: Space? = null): Int {
        val split = SpaceTree.besideNetworks(spaces, networks)
        val open = split.inNetwork.keys.firstOrNull { n -> n == network || split.inNetwork[n].orEmpty().any { it.id == picked?.id } }
        var tile = 0
        val scene = ImageComposeScene(72 * 2, 900 * 2, Density(2f)) {
            NectarTheme {
                tile = MaterialTheme.colorScheme.secondaryContainer.toArgb()
                NetworkRail(
                    profiles = emptyList(), onSelectProfile = {}, onManageProfiles = {}, onAddProfile = {},
                    networks = networks, selected = network, networkPicked = picked == null,
                    counts = mapOf(null to RailCount(9, 0), Network.WhatsApp to RailCount(6, 0), Network.Telegram to RailCount(1, 0)),
                    signingOut = false, onSelect = {},
                    openNetwork = open,
                    groups = { n -> SmallSpaceButtons(split.inNetwork[n].orEmpty(), picked, mapOf("club" to 2), { null }, {}) },
                    spaces = { SpaceRailButtons(split.own, emptyList(), picked, mapOf("family" to 3), { null }, {}, {}, {}) },
                    onQuickSwitch = {}, onShowScheduled = {}, onShowShortcuts = {}, onVerify = {}, onEncryptStorage = null,
                    onShowNotifications = {}, onShowSettings = {}, onShowGeneral = {}, onShowBridges = null, onShowUpdates = {}, onSignOut = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        try {
            scene.render(0).close()
            return scene.render(1_000_000_000).use { image ->
                System.getenv("NECTAR_SCREENSHOTS")?.let { File(it, "rail-$name.png").writeBytes(image.encodeToData()!!.bytes) }
                // Left of the initials, where every tile is its plain colour: count the tiles going down,
                // from below Nectar's own button, which has that colour too.
                Bitmap.makeFromImage(image).use { b ->
                    (140 until b.height).count { y -> b.getColor(50, y) == tile && b.getColor(50, y - 1) != tile }
                }
            }
        } finally {
            scene.close()
        }
    }

    @Test
    fun `a bridge's list of all your chats has no second button`() {
        // Only Family and Work, though there are five spaces.
        assertEquals(2, draw("closed", spaces, network = null))
        // WhatsApp's community shows while WhatsApp is open, or itself.
        assertEquals(3, draw("open", spaces, Network.WhatsApp))
        assertEquals(3, draw("group", spaces, network = null, picked = club))
        // No spaces of your own.
        assertEquals(0, draw("none", spaces.drop(2), network = null))
    }

    @Test
    fun `two accounts on a network can be told apart`() {
        assertEquals(5, draw("accounts", spaces + account(Network.WhatsApp, "Work phone"), Network.WhatsApp))
    }
}
