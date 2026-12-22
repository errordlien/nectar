package app.nectar.desktop.update

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import org.json.JSONObject

/** Something about the update can't be trusted; it must not be installed. */
class UntrustedUpdateException(message: String) : Exception(message)

/**
 * What the release workflow says about a Windows build (nectar-windows.json),
 * written and signed by .github/scripts/SignUpdate.java.
 */
data class UpdateManifest(
    /** The version people see, like 0.0.1 or 0.0.1-nightly.133. */
    val version: String,
    /** Rises with every build, so it decides what's newer; versions restarted at 0.0.1 once. */
    val build: Int,
    val channel: String,
    val file: String,
    val sha256: String,
    val size: Long,
) {
    companion object {
        const val ASSET = "nectar-windows.json"
        const val SIGNATURE_ASSET = "nectar-windows.json.sig"

        /**
         * Reads [manifest] only if [signature] over exactly those bytes was made
         * by the certificate whose SHA-256 is [signerSha256]. The installers
         * aren't code-signed, so this is what proves they came from our build:
         * it's the key that signs the APK.
         */
        fun verify(manifest: ByteArray, signature: ByteArray, signerSha256: String): UpdateManifest {
            val ok = try {
                val json = JSONObject(signature.decodeToString())
                val certBytes = Base64.getDecoder().decode(json.getString("certificate"))
                if (!sha256(certBytes).equals(signerSha256, ignoreCase = true)) {
                    throw UntrustedUpdateException("The update was signed with a different key.")
                }
                val cert = CertificateFactory.getInstance("X.509")
                    .generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate
                Signature.getInstance(if (cert.publicKey.algorithm == "EC") "SHA256withECDSA" else "SHA256withRSA").run {
                    initVerify(cert.publicKey)
                    update(manifest)
                    verify(Base64.getDecoder().decode(json.getString("signature")))
                }
            } catch (e: UntrustedUpdateException) {
                throw e
            } catch (e: Exception) {
                throw UntrustedUpdateException("The update's signature couldn't be read (${e.message}).")
            }
            if (!ok) throw UntrustedUpdateException("The update's signature doesn't match.")
            val json = JSONObject(manifest.decodeToString())
            return UpdateManifest(
                version = json.getString("name"),
                build = json.getInt("build"),
                channel = json.getString("channel"),
                file = json.getString("file"),
                sha256 = json.getString("sha256"),
                size = json.getLong("size"),
            )
        }

        private fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).toHex()
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
