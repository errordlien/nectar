package app.nectar.core.matrix.calls

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * One end of the private line between someone sharing a screen and one person
 * watching. Drawings, mouse moves and keys go over it, through the call's
 * media server, which can't read or change them: the key travelled in an
 * encrypted Matrix message.
 *
 * A packet is the line's id (8 bytes), a rising number (8 bytes) and the
 * AES-GCM sealed text. The number stops anyone playing an old packet again.
 */
internal class ShareLine(val id: ByteArray, key: ByteArray, private val sharer: Boolean) {
    private val key = SecretKeySpec(key, "AES")
    private var sent = 0L
    private var received = 0L

    init {
        require(id.size == ID_BYTES && key.size == KEY_BYTES)
    }

    fun seal(text: String): ByteArray {
        val header = ByteBuffer.allocate(HEADER_BYTES).put(id).putLong(++sent).array()
        return header + cipher(Cipher.ENCRYPT_MODE, header, sent, fromSharer = sharer).doFinal(text.encodeToByteArray())
    }

    /** Null unless the other end sealed it, after everything opened so far. */
    fun open(packet: ByteArray): String? {
        if (packet.size <= HEADER_BYTES || !packet.copyOf(ID_BYTES).contentEquals(id)) return null
        val number = ByteBuffer.wrap(packet, ID_BYTES, Long.SIZE_BYTES).getLong()
        if (number <= received) return null
        val text = try {
            cipher(Cipher.DECRYPT_MODE, packet.copyOf(HEADER_BYTES), number, fromSharer = !sharer)
                .doFinal(packet, HEADER_BYTES, packet.size - HEADER_BYTES)
        } catch (_: GeneralSecurityException) {
            return null
        }
        received = number
        return text.decodeToString()
    }

    private fun cipher(mode: Int, header: ByteArray, number: Long, fromSharer: Boolean): Cipher {
        // Each direction counts from 1, so the direction has to be part of the nonce.
        val nonce = ByteBuffer.allocate(12).putInt(if (fromSharer) 1 else 2).putLong(number).array()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, nonce))
            updateAAD(header)
        }
    }

    companion object {
        const val ID_BYTES = 8
        const val KEY_BYTES = 32
        const val HEADER_BYTES = ID_BYTES + Long.SIZE_BYTES

        /** Which line a packet belongs to. */
        fun idOf(packet: ByteArray): String? = if (packet.size > HEADER_BYTES) name(packet.copyOf(ID_BYTES)) else null

        fun name(id: ByteArray): String = id.joinToString("") { "%02x".format(it) }
    }
}
