package app.nectar.core.matrix

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.nectar.core.matrix.accounts.Accounts
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android [SessionStore]: the session is encrypted with an AES-GCM key held in
 * the Android Keystore.
 *
 * File layout: [12-byte IV][ciphertext+tag]. Stored in noBackupFilesDir so
 * access tokens never leave the device via Auto Backup.
 */
class KeystoreSessionStore(
    context: Context,
    /** The account's slot; see [Accounts]. */
    slotId: String = Accounts.FIRST,
) : SessionStore {

    private val file = File(context.noBackupFilesDir, if (slotId == Accounts.FIRST) FIRST_FILE else "$PREFIX$slotId$SUFFIX")

    @Synchronized
    override fun load(): StoredSession? {
        if (!file.exists()) return null
        return runCatching {
            val bytes = file.readBytes()
            val iv = bytes.copyOfRange(0, IV_LENGTH)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv))
            val plain = cipher.doFinal(bytes, IV_LENGTH, bytes.size - IV_LENGTH)
            StoredSession.fromJson(plain.decodeToString())
        }.getOrElse {
            // Key was wiped (e.g. lock screen removed) or file corrupted: start fresh.
            file.delete()
            null
        }
    }

    @Synchronized
    override fun save(stored: StoredSession) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(stored.toJson().encodeToByteArray())
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeBytes(cipher.iv + encrypted)
        tmp.renameTo(file)
    }

    @Synchronized
    override fun clear() {
        file.delete()
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "nectar_session_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val TAG_BITS = 128
        private const val FIRST_FILE = "session.bin"
        private const val PREFIX = "session-"
        private const val SUFFIX = ".bin"

        /** Slots with a saved session, the first account and then the others in the order they were added. */
        fun savedSlots(context: Context): List<String> {
            val names = context.noBackupFilesDir.list().orEmpty()
            val others = names.filter { it.startsWith(PREFIX) && it.endsWith(SUFFIX) }
                .map { it.removePrefix(PREFIX).removeSuffix(SUFFIX) }
                .sorted()
            return listOfNotNull(Accounts.FIRST.takeIf { FIRST_FILE in names }) + others
        }
    }
}
