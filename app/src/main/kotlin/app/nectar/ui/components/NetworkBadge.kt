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

/** Brand-ish colour per network, for badges and chips. */
val Network.color: Color
    get() = when (this) {
        Network.Matrix -> Color(0xFF0DBD8B)
        Network.WhatsApp -> Color(0xFF25D366)
        Network.Signal -> Color(0xFF3A76F0)
        Network.Telegram -> Color(0xFF26A5E4)
        Network.Messenger -> Color(0xFF0866FF)
        Network.Instagram -> Color(0xFFE1306C)
        Network.GoogleMessages -> Color(0xFF1A73E8)
        Network.GoogleVoice -> Color(0xFF34A853)
        Network.GoogleChat -> Color(0xFF00AC47)
        Network.IMessage -> Color(0xFF34C759)
        Network.Discord -> Color(0xFF5865F2)
        Network.Slack -> Color(0xFF611F69)
        Network.LinkedIn -> Color(0xFF0A66C2)
        Network.Twitter -> Color(0xFF14171A)
        Network.Bluesky -> Color(0xFF1185FE)
        Network.Line -> Color(0xFF06C755)
        Network.Unknown -> Color(0xFF757575)
    }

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
