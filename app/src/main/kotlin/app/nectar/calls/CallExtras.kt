package app.nectar.calls

import android.content.Intent
import app.nectar.core.matrix.accounts.ChatKey
import app.nectar.core.matrix.calls.CallNetwork
import app.nectar.core.matrix.calls.CallPhase
import app.nectar.core.matrix.calls.CallSignal

/** The chat it rings in, for the account it rings. */
internal val CallSignal.chat: ChatKey get() = ChatKey(accountId, roomId)

/** Carries a [CallSignal] through notification and activity intents. */
internal object CallExtras {
    private const val P = "app.nectar.call."

    fun put(intent: Intent, call: CallSignal): Intent = intent
        .putExtra(P + "accountId", call.accountId)
        .putExtra(P + "roomId", call.roomId)
        .putExtra(P + "eventId", call.eventId)
        .putExtra(P + "roomName", call.roomName)
        .putExtra(P + "isDirect", call.isDirect)
        .putExtra(P + "callerId", call.callerId)
        .putExtra(P + "callerName", call.callerName)
        .putExtra(P + "callerAvatarUrl", call.callerAvatarUrl)
        .putExtra(P + "network", call.network.name)
        .putExtra(P + "phase", call.phase.name)
        .putExtra(P + "isVideo", call.isVideo)
        .putExtra(P + "timestamp", call.timestampMillis)
        .putExtra(P + "phone", call.phoneNumber)
        .putExtra(P + "customName", call.customName)
        .putExtra(P + "expiresAt", call.expiresAtMillis ?: 0L)

    fun get(intent: Intent?): CallSignal? {
        intent ?: return null
        return CallSignal(
            accountId = intent.getStringExtra(P + "accountId") ?: return null,
            roomId = intent.getStringExtra(P + "roomId") ?: return null,
            eventId = intent.getStringExtra(P + "eventId") ?: return null,
            roomName = intent.getStringExtra(P + "roomName").orEmpty(),
            isDirect = intent.getBooleanExtra(P + "isDirect", false),
            callerId = intent.getStringExtra(P + "callerId") ?: return null,
            callerName = intent.getStringExtra(P + "callerName").orEmpty(),
            callerAvatarUrl = intent.getStringExtra(P + "callerAvatarUrl"),
            network = enumValueOrNull<CallNetwork>(intent.getStringExtra(P + "network")) ?: CallNetwork.Unknown,
            phase = enumValueOrNull<CallPhase>(intent.getStringExtra(P + "phase")) ?: CallPhase.Ringing,
            isVideo = intent.getBooleanExtra(P + "isVideo", false),
            timestampMillis = intent.getLongExtra(P + "timestamp", 0L),
            phoneNumber = intent.getStringExtra(P + "phone"),
            expiresAtMillis = intent.getLongExtra(P + "expiresAt", 0L).takeIf { it > 0 },
            customName = intent.getStringExtra(P + "customName"),
        )
    }

    private inline fun <reified T : Enum<T>> enumValueOrNull(name: String?): T? =
        enumValues<T>().firstOrNull { it.name == name }
}
