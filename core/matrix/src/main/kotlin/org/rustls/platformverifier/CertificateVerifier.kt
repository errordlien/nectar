// Adapted from rustls-platform-verifier's Android component
// (https://github.com/rustls/rustls-platform-verifier, MIT OR Apache-2.0,
// Copyright (c) 2022 1Password). Changes for Nectar:
// - Revocation is only checked when the server staples an OCSP response.
//   Android's PKIX revocation checker can't handle certificates without an
//   OCSP responder (Let's Encrypt stopped including one in 2025) and reports
//   them as revoked, which broke every request to such servers
//   (matrix-org/matrix-rust-sdk#7013, rustls-platform-verifier#221).
//   Browsers don't do online revocation checks either.
// - Test-only mock roots removed.
// - The last failure is kept in [TlsDiagnostics] so the UI can say why a
//   connection was refused instead of "error sending request".
//
// Called from Rust over JNI: package, class, method name and signature, and
// VerificationResult's `code`/`message` fields must not change.
package org.rustls.platformverifier

import android.annotation.SuppressLint
import android.content.Context
import android.net.http.X509TrustManagerExtensions
import android.util.Log
import app.nectar.core.matrix.TlsDiagnostics
import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.MessageDigest
import java.security.PublicKey
import java.security.cert.CertPathValidator
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateFactory
import java.security.cert.CertificateNotYetValidException
import java.security.cert.CertificateParsingException
import java.security.cert.PKIXBuilderParameters
import java.security.cert.PKIXRevocationChecker
import java.security.cert.X509Certificate
import java.util.Date
import java.util.EnumSet
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

// Must match the Rust definition.
private enum class StatusCode(val value: Int) {
    Ok(0),
    Unavailable(1),
    Expired(2),
    UnknownCert(3),
    Revoked(4),
    InvalidEncoding(5),
    InvalidExtension(6),
}

private class VerificationResult(
    status: StatusCode,
    @Suppress("unused") val message: String? = null,
) {
    @Suppress("unused")
    private val code: Int = status.value
}

@Suppress("unused")
@SuppressLint("LongLogTag")
internal object CertificateVerifier {
    private const val TAG = "rustls-platform-verifier-android"

    private val certFactory: CertificateFactory = CertificateFactory.getInstance("X.509")

    private val systemTrustAnchorCache = hashSetOf<Pair<X500Principal, PublicKey>>()

    private val systemCertificateDirectory: File? = System.getenv("ANDROID_ROOT")?.let { rootPath ->
        File("$rootPath/etc/security/cacerts")
    }

    // AndroidCAStore holds the system roots plus any CA the user installed.
    private val systemKeystore: KeyStore? = try {
        KeyStore.getInstance("AndroidCAStore").apply { load(null) }
    } catch (e: Exception) {
        Log.e(TAG, "AndroidCAStore unavailable: $e")
        null
    }

    private val systemTrustManager: X509TrustManagerExtensions? by lazy {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        try {
            factory.init(systemKeystore)
            factory.trustManagers.firstNotNullOfOrNull { it as? X509TrustManager }
                ?.let { X509TrustManagerExtensions(it) }
        } catch (e: Exception) {
            Log.e(TAG, "no usable trust manager: $e")
            null
        }
    }

    @JvmStatic
    @Synchronized
    private fun verifyCertificateChain(
        @Suppress("UNUSED_PARAMETER") context: Context,
        serverName: String,
        authMethod: String,
        allowedEkus: Array<String>,
        ocspResponse: ByteArray?,
        time: Long,
        certChain: Array<ByteArray>,
    ): VerificationResult {
        val result = verify(serverName, authMethod, allowedEkus, ocspResponse, time, certChain)
        val code = result.second
        if (code != StatusCode.Ok) {
            val detail = listOfNotNull(code.name, result.first).joinToString(": ")
            Log.w(TAG, "rejected certificate for $serverName: $detail")
            TlsDiagnostics.record(serverName, describe(code), result.first)
        }
        return VerificationResult(code, result.first)
    }

    private fun describe(code: StatusCode): String = when (code) {
        StatusCode.Ok -> "OK"
        StatusCode.Unavailable -> "the phone's certificate store couldn't be loaded"
        StatusCode.Expired -> "the server's certificate has expired or isn't valid yet"
        StatusCode.UnknownCert -> "the server's certificate isn't trusted by this phone (self-signed, private CA, or missing intermediate certificate)"
        StatusCode.Revoked -> "the server's certificate was reported as revoked"
        StatusCode.InvalidEncoding -> "the server sent a malformed certificate"
        StatusCode.InvalidExtension -> "the server's certificate isn't allowed for TLS servers"
    }

    private fun verify(
        serverName: String,
        authMethod: String,
        allowedEkus: Array<String>,
        ocspResponse: ByteArray?,
        time: Long,
        certChain: Array<ByteArray>,
    ): Pair<String?, StatusCode> {
        val certificateChain = certChain.map { bytes ->
            try {
                certFactory.generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate
            } catch (e: CertificateException) {
                return e.toString() to StatusCode.InvalidEncoding
            }
        }
        // rustls always passes the end-entity certificate first.
        val endEntity = certificateChain[0]

        try {
            endEntity.checkValidity(Date(time))
        } catch (e: CertificateExpiredException) {
            return e.toString() to StatusCode.Expired
        } catch (e: CertificateNotYetValidException) {
            return e.toString() to StatusCode.Expired
        }

        if (!verifyCertUsage(endEntity, allowedEkus)) return null to StatusCode.InvalidExtension

        val trustManager = systemTrustManager ?: return null to StatusCode.Unavailable

        // Chain building and trust only; the hostname is checked in Rust.
        val validChain = try {
            trustManager.checkServerTrusted(certificateChain.toTypedArray(), authMethod, serverName)
        } catch (e: CertificateException) {
            var root: Throwable = e
            while (root.cause != null && root.cause !== root) root = root.cause!!
            return root.toString() to when (root) {
                is CertificateExpiredException, is CertificateNotYetValidException -> StatusCode.Expired
                else -> StatusCode.UnknownCert
            }
        }

        // Revocation: only when the server stapled OCSP for a publicly trusted
        // chain. Never fetch over the network (see the note at the top).
        if (ocspResponse != null && isKnownRoot(validChain.last())) {
            val validator = CertPathValidator.getInstance("PKIX")
            val checker = (validator.revocationChecker as PKIXRevocationChecker).apply {
                options = EnumSet.of(
                    PKIXRevocationChecker.Option.SOFT_FAIL,
                    PKIXRevocationChecker.Option.ONLY_END_ENTITY,
                    PKIXRevocationChecker.Option.NO_FALLBACK,
                )
                ocspResponses = mapOf(endEntity to ocspResponse)
            }
            val parameters = PKIXBuilderParameters(systemKeystore, null).apply {
                certPathCheckers = listOf(checker)
                isRevocationEnabled = false
            }
            try {
                validator.validate(certFactory.generateCertPath(validChain), parameters)
            } catch (e: CertPathValidatorException) {
                return e.toString() to StatusCode.Revoked
            }
        }

        return null to StatusCode.Ok
    }

    private fun verifyCertUsage(certificate: X509Certificate, allowedEkus: Array<String>): Boolean {
        val ekus = try {
            certificate.extendedKeyUsage
        }
        // This should be unreachable, but could happen.
        catch (_: CertificateParsingException) {
            return false
        } catch (_: NullPointerException) {
            // According to Chromium's implementation, this can crash when the EKU data is malformed.
            Log.w(TAG, "exception handling certificate EKU")
            return false
        } ?: return true // If the list is empty, we have nothing to do.

        return ekus.any { allowedEkus.contains(it) }
    }

    // Android hashes a principal using the first four bytes of its MD5 digest, encoded in
    // lowercase hex and reversed.
    //
    // Ref: https://source.chromium.org/chromium/chromium/src/+/main:net/android/java/src/org/chromium/net/X509Util.java;l=339
    private fun hashPrincipal(principal: X500Principal): String {
        val hexDigits = "0123456789abcdef".toCharArray()
        val digest = MessageDigest.getInstance("MD5").digest(principal.encoded)
        val hexChars = CharArray(8)

        for (i in 0..3) {
            // Kotlin doesn't support bitwise operators for bytes, only Int and Long.
            val digestByte = digest[3 - i].toInt()
            hexChars[2 * i] = hexDigits[(digestByte shr 4) and 0xf]
            hexChars[2 * i + 1] = hexDigits[digestByte and 0xf]
        }

        return String(hexChars)
    }

    // Check if CA root is known or not.
    // Known means installed in root CA store, either a preset public CA or a custom one installed by an enterprise/user.
    //
    // Ref: https://source.chromium.org/chromium/chromium/src/+/main:net/android/java/src/org/chromium/net/X509Util.java;l=351
    private fun isKnownRoot(root: X509Certificate): Boolean {
        // System keystore and cert directory must be non-null to perform checking
        systemKeystore?.let { loadedSystemKeystore ->
            systemCertificateDirectory?.let { loadedSystemCertificateDirectory ->

                // Check the in-memory cache first
                val key = Pair(root.subjectX500Principal, root.publicKey)
                if (systemTrustAnchorCache.contains(key)) {
                    return true
                }

                // System trust anchors are stored under a hash of the principal.
                // In case of collisions, append number.
                val hash = hashPrincipal(root.subjectX500Principal)
                var i = 0
                while (true) {
                    val alias = "$hash.$i"
                    i += 1

                    if (!File(loadedSystemCertificateDirectory, alias).exists()) {
                        break
                    }

                    val anchor = loadedSystemKeystore.getCertificate("system:$alias")

                    // It's possible for `anchor` to be `null` if the user deleted a trust anchor.
                    // Continue iterating as there may be further collisions after the deleted anchor.
                    if (anchor == null) {
                        continue
                        // This should never happen
                    } else if (anchor !is X509Certificate) {
                        // SAFETY: This logs a unique identifier (hash value) only in cases where a file within the
                        // system's root trust store is not a valid X509 certificate (extremely unlikely error).
                        // The hash doesn't tell us any sensitive information about the invalid cert or reveal any of
                        // its contents - it just lets us ID the bad file if a user is having TLS failure issues.
                        Log.e(TAG, "anchor is not a certificate, alias: $alias")
                        continue
                        // If subject and public key match, it's a system root.
                    } else {
                        if ((root.subjectX500Principal == anchor.subjectX500Principal) && (root.publicKey == anchor.publicKey)) {
                            systemTrustAnchorCache.add(key)
                            return true
                        }
                    }
                }
            }
        }

        // Not found in cache or store: non-public
        return false
    }
}
