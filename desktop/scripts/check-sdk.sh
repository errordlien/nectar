#!/usr/bin/env bash
# Checks what a compiler can't about the sdk-android version in
# gradle/libs.versions.toml. Quick, so an update that can't work fails here
# rather than after the 50-minute Windows build.
set -euo pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
toml=$root/gradle/libs.versions.toml
version=$(sed -nE 's/^matrixRustSdk = "([^"]+)".*/\1/p' "$toml")
jna=$(sed -nE 's/^jna = "([^"]+)".*/\1/p' "$toml")
fail() { echo "::error::$*"; exit 1; }

# The rustls-platform-verifier-android release our CertificateVerifier.kt was
# last compared with. Rust calls that class by name, so a change in how it's
# called compiles fine and then breaks every connection on Android.
verifier=0.2.0

# 1. The release has source to build the Windows library from.
commit=$("$root/desktop/scripts/build-sdk.sh" --print-commit) \
    || fail "sdk-android $version has no sdk-v$version tag upstream, so Windows can't be built to match. Wait for the tag, or for the next release."

# 2. JNA is the version the bindings were generated for.
want=$(curl -fsSL --retry 8 --retry-max-time 300 "https://repo1.maven.org/maven2/org/matrix/rustcomponents/sdk-android/$version/sdk-android-$version.pom" \
    | tr -d ' \n' | sed -nE 's|.*<artifactId>jna</artifactId><version>([^<]+)</version>.*|\1|p')
[ -n "$want" ] || fail "Couldn't read which JNA sdk-android $version needs."
[ "$want" = "$jna" ] || fail "sdk-android $version needs JNA $want, but libs.versions.toml has $jna. Change jna to $want."

# 3. Android's certificate check is still called the way we implement it.
now=$(curl -fsSL --retry 8 --retry-max-time 300 "https://raw.githubusercontent.com/matrix-org/matrix-rust-sdk/$commit/Cargo.lock" \
    | grep -A1 '^name = "rustls-platform-verifier-android"$' | sed -nE 's/^version = "([^"]+)"$/\1/p')
[ "$now" = "$verifier" ] || fail "sdk-android $version uses rustls-platform-verifier-android ${now:-(none)}, not $verifier. Compare its CertificateVerifier.kt with ours in core/matrix, then change the version in check-sdk.sh."

echo "sdk-android $version: matrix-rust-sdk $commit, JNA $jna, rustls-platform-verifier-android $verifier"
