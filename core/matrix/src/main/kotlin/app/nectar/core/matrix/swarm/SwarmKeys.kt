package app.nectar.core.matrix.swarm

import java.io.ByteArrayInputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

/*
 * How Hive apps lock what they keep for a person, as far as reading Swarm's
 * part of it takes. Honeycomb's docs/SETTINGS-SYNC.md has the rules for the
 * settings key, and Swarm's ServerChats.kt is where the stored items come from.
 */

internal fun bytes64(text: String): ByteArray? = runCatching { Base64.getDecoder().decode(text.trimEnd('=')) }.getOrNull()
internal fun text64(bytes: ByteArray): String = Base64.getEncoder().withoutPadding().encodeToString(bytes)
internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
private fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
private fun JSONObject.bytes(name: String): ByteArray? = (opt(name) as? String)?.let(::bytes64)

/**
 * What opens the projects and chats Swarm keeps on Honeycomb. Both parts are
 * made from the person's settings key, which Nectar doesn't keep: that one
 * also opens Swarm's settings, with the keys to their AI accounts in them.
 */
class SwarmKeys private constructor(private val seal: ByteArray, private val names: ByteArray) {

    private fun label(text: String, bytes: Int) = hex(hmac(names, text.encodeToByteArray()).copyOf(bytes))

    /** Tells this key's items from ones saved with an earlier key. */
    private val mark = label("key", 4)

    /** What the item [id] of a [kind] is called on the server. */
    fun name(kind: Char, id: String): String = "$kind-$mark-" + label("$kind $id", 20)

    fun made(name: String, kind: Char): Boolean = name.startsWith("$kind-$mark-")

    /** What's in the item [name] of [user]; null if another key closed it, it's damaged, or a newer Swarm wrote it. */
    fun open(user: String, name: String, sealed: ByteArray): ByteArray? {
        if (sealed.size < HEADER + 17 || sealed[0] != FORMAT) return null
        return try {
            val body = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(seal, "AES"), GCMParameterSpec(128, sealed, 1, 12))
                updateAAD("net.hive.store\n$user\nswarm\n$name".encodeToByteArray())
                doFinal(sealed, HEADER, sealed.size - HEADER)
            }
            if (body[0] == 0.toByte()) body.copyOfRange(1, body.size)
            else InflaterInputStream(ByteArrayInputStream(body, 1, body.size - 1)).use { it.readBytes() }
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: java.io.IOException) {
            null
        }
    }

    /** For the device's own encrypted storage only. */
    internal fun save(): String = text64(seal + names)

    companion object {
        private const val FORMAT: Byte = 1
        /** The format and the nonce. */
        private const val HEADER = 13

        internal fun of(settingsKey: ByteArray) =
            SwarmKeys(hmac(settingsKey, "net.hive.store seal".encodeToByteArray()), hmac(settingsKey, "net.hive.store names".encodeToByteArray()))

        internal fun load(saved: String): SwarmKeys? =
            bytes64(saved)?.takeIf { it.size == 64 }?.let { SwarmKeys(it.copyOf(32), it.copyOfRange(32, 64)) }
    }
}

/** The settings key as verified devices keep it: closed with the key that signs the account's devices. */
internal object DeviceEntry {
    fun open(stored: JSONObject, signingKey: ByteArray, user: String): ByteArray? {
        val sealed = stored.bytes("sealed")?.takeIf { it.size == 60 } ?: return null
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                // HKDF with no salt.
                val key = hmac(hmac(ByteArray(32), signingKey), "net.hive.settings.key".encodeToByteArray() + 1)
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12))
                updateAAD("net.hive.settings.key\n$user".encodeToByteArray())
                doFinal(sealed, 12, 48)
            }
        } catch (_: GeneralSecurityException) {
            null
        }
    }
}

/** The key behind an account's recovery key. It opens Matrix secret storage, and is never kept. */
internal class RecoveryKey private constructor(private val key: ByteArray) {

    /** Whether this is the key that [about] describes. */
    fun fits(about: JSONObject): Boolean {
        if (about.optString("algorithm") != ALGORITHM) return false
        val iv = about.bytes("iv")?.takeIf { it.size == 16 } ?: return false
        val mac = about.bytes("mac") ?: return false
        val (aes, check) = keys("")
        return MessageDigest.isEqual(mac, hmac(check, crypt(aes, iv, ByteArray(32))))
    }

    /** The secret [name], from its account data [stored]; null if it isn't closed with the key [keyId], or is damaged. */
    fun open(name: String, stored: JSONObject?, keyId: String): String? {
        val entry = stored?.optJSONObject("encrypted")?.optJSONObject(keyId) ?: return null
        val iv = entry.bytes("iv")?.takeIf { it.size == 16 } ?: return null
        val closed = entry.bytes("ciphertext") ?: return null
        val mac = entry.bytes("mac") ?: return null
        val (aes, check) = keys(name)
        return if (MessageDigest.isEqual(mac, hmac(check, closed))) crypt(aes, iv, closed).decodeToString() else null
    }

    private fun crypt(aes: ByteArray, iv: ByteArray, data: ByteArray) =
        Cipher.getInstance("AES/CTR/NoPadding").run { init(Cipher.DECRYPT_MODE, SecretKeySpec(aes, "AES"), IvParameterSpec(iv)); doFinal(data) }

    /** HKDF with no salt: one key to encrypt with and one to check with. */
    private fun keys(name: String): Pair<ByteArray, ByteArray> {
        val base = hmac(ByteArray(32), key)
        val first = hmac(base, name.encodeToByteArray() + 1)
        return first to hmac(base, first + name.encodeToByteArray() + 2)
    }

    companion object {
        private const val ALGORITHM = "m.secret_storage.v1.aes-hmac-sha2"
        private const val DIGITS = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
        /** The server says how often to repeat; more than this would only keep the phone busy. */
        private const val MAX_ROUNDS = 5_000_000

        /** The key [typed] stands for: a recovery key, or the phrase some accounts have instead. Slow for a phrase. */
        fun from(typed: String, about: JSONObject): RecoveryKey? = (read(typed) ?: fromPhrase(typed, about))?.takeIf { it.fits(about) }

        private fun read(typed: String): RecoveryKey? {
            val text = typed.filterNot { it.isWhitespace() }
            if (text.length !in 40..60) return null
            var number = java.math.BigInteger.ZERO
            for (c in text) {
                val digit = DIGITS.indexOf(c).takeIf { it >= 0 } ?: return null
                number = number * 58.toBigInteger() + digit.toBigInteger()
            }
            // The first byte is above 0x7F, so a zero comes ahead of it.
            val all = number.toByteArray().let { if (it.size == 36 && it[0] == 0.toByte()) it.copyOfRange(1, 36) else it }
            if (all.size != 35 || all[0] != 0x8B.toByte() || all[1] != 0x01.toByte() || all.fold(0) { x, b -> x xor b.toInt() } != 0) return null
            return RecoveryKey(all.copyOfRange(2, 34))
        }

        private fun fromPhrase(phrase: String, about: JSONObject): RecoveryKey? {
            val how = about.optJSONObject("passphrase")?.takeIf { it.optString("algorithm") == "m.pbkdf2" } ?: return null
            val salt = how.optString("salt").encodeToByteArray()
            val rounds = how.optInt("iterations")
            if (phrase.isEmpty() || salt.isEmpty() || rounds !in 1..MAX_ROUNDS || how.optInt("bits", 256) != 256) return null
            return RecoveryKey(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(PBEKeySpec(phrase.toCharArray(), salt, rounds, 256)).encoded)
        }
    }
}
