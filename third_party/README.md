# Vendored third-party artifacts

## rustls-platform-verifier (Kotlin component) 0.1.1

`maven/rustls/rustls-platform-verifier/0.1.1/` is copied unchanged from the
`rustls-platform-verifier-android` 0.1.1 crate on crates.io (MIT OR Apache-2.0).

matrix-rust-sdk's native library uses rustls-platform-verifier 0.7.1 for TLS,
which calls back into this Kotlin class through JNI. Upstream only publishes
the AAR on a GitHub branch, and 0.2.0 (the version 0.7.1 nominally pairs with)
couldn't be resolved there. 0.1.1 was checked to be wire-compatible with the
0.7.1 Rust side:

- same JNI method: `CertificateVerifier.verifyCertificateChain(Context, String,
  String, String[], byte[], long, byte[][]): VerificationResult`
- same `VerificationResult` fields (`code: Int`, `message: String?`)
- same `StatusCode` values 0–6 (Ok, Unavailable, Expired, UnknownCert,
  Revoked, InvalidEncoding, InvalidExtension)

Re-check all three whenever `sdk-android` is bumped, and switch to the
upstream artifact once 0.2.x is resolvable.
