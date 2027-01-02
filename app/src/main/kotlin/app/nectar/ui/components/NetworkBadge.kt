package app.nectar.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nectar.core.matrix.contacts.Network
import app.nectar.ui.media.Avatar
import app.nectar.ui.shared.color

/** One or two letters that stand for the network inside a tiny badge. */
val Network.glyph: String
    get() = when (this) {
        Network.Matrix -> "[m]"
        Network.WhatsApp -> "W"
        Network.Signal -> "S"
        Network.Telegram -> "T"
        Network.Messenger -> "M"
        Network.Instagram -> "IG"
        Network.GoogleMessages -> "SMS"
        Network.GoogleVoice -> "GV"
        Network.GoogleChat -> "GC"
        Network.IMessage -> "iM"
        Network.Discord -> "D"
        Network.Slack -> "S"
        Network.LinkedIn -> "in"
        Network.Twitter -> "X"
        Network.Bluesky -> "B"
        Network.Line -> "L"
        Network.Unknown -> "?"
    }

/** Small round badge with the network's colour and glyph. */
@Composable
fun NetworkBadge(network: Network, size: Dp = 18.dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape)
            .background(network.color, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        val fontSize = when {
            network.glyph.length >= 3 -> (size.value * 0.32f).sp
            network.glyph.length == 2 -> (size.value * 0.42f).sp
            else -> (size.value * 0.55f).sp
        }
        Text(network.glyph, color = Color.White, fontSize = fontSize, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** A labelled pill: "● WhatsApp". */
@Composable
fun NetworkChip(network: Network, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(50),
        color = network.color.copy(alpha = 0.15f),
        modifier = modifier,
    ) {
        androidx.compose.foundation.layout.Row(
            Modifier.padding(start = 4.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NetworkBadge(network, size = 14.dp)
            Text(
                network.label,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

/**
 * An avatar with the network badge(s) in the corner, Beeper-style. With
 * several networks (a merged person) the badges stack.
 */
@Composable
fun BadgedAvatar(
    name: String,
    url: String?,
    networks: List<Network>,
    size: Dp = 52.dp,
    modifier: Modifier = Modifier,
) {
    Box(modifier) {
        Avatar(name, url, size = size)
        val shown = networks.filter { it != Network.Matrix }.distinct().take(3)
        shown.forEachIndexed { i, network ->
            NetworkBadge(
                network,
                size = (size.value * 0.38f).dp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 2.dp - (i * size.value * 0.24f).dp, y = 2.dp),
            )
        }
    }
}
