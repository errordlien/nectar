# matrix-rust-sdk bindings are called through JNA; keep them intact.
-keep class org.matrix.rustcomponents.sdk.** { *; }
-keep class uniffi.** { *; }
-keep class com.sun.jna.** { *; }
-dontwarn java.awt.**
-keep class org.matrix.rustsdk.** { *; }
-keep, includedescriptorclasses class org.rustls.platformverifier.** { *; }
# UnifiedPush connector pulls in Tink for Web Push decryption; its compile-only
# annotations aren't on the runtime classpath.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
