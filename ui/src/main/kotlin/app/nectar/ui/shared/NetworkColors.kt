package app.nectar.ui.shared

import androidx.compose.ui.graphics.Color
import app.nectar.core.matrix.contacts.Network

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
