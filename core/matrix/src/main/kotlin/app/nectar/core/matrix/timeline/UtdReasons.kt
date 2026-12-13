package app.nectar.core.matrix.timeline

import org.matrix.rustcomponents.sdk.EncryptedMessage
import uniffi.matrix_sdk_crypto.UtdCause

/** Maps the SDK's description of an undecryptable event to a [UtdReason]. */
internal fun utdReason(msg: EncryptedMessage): UtdReason = when (msg) {
    is EncryptedMessage.MegolmV1AesSha2 -> utdReason(msg.cause)
    is EncryptedMessage.OlmV1Curve25519AesSha2, EncryptedMessage.Unknown -> UtdReason.Unknown
}

internal fun utdReason(cause: UtdCause): UtdReason = when (cause) {
    UtdCause.UNKNOWN -> UtdReason.WaitingForKey
    UtdCause.SENT_BEFORE_WE_JOINED -> UtdReason.SentBeforeJoined
    UtdCause.VERIFICATION_VIOLATION -> UtdReason.IdentityChanged
    UtdCause.UNSIGNED_DEVICE, UtdCause.UNKNOWN_DEVICE -> UtdReason.InsecureDevice
    UtdCause.HISTORICAL_MESSAGE_AND_BACKUP_IS_DISABLED -> UtdReason.HistoryNeedsKeyStorage
    UtdCause.WITHHELD_FOR_UNVERIFIED_OR_INSECURE_DEVICE -> UtdReason.WithheldUnverifiedDevice
    UtdCause.WITHHELD_BY_SENDER -> UtdReason.WithheldBySender
    UtdCause.HISTORICAL_MESSAGE_AND_DEVICE_IS_UNVERIFIED -> UtdReason.HistoryNeedsVerification
    UtdCause.MALFORMED -> UtdReason.Malformed
}
