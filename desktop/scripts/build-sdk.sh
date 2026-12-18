#!/usr/bin/env bash
# Builds matrix_sdk_ffi (the Matrix Rust SDK's native library) for the desktop
# app, from the exact matrix-rust-sdk commit behind the sdk-android version in
# gradle/libs.versions.toml, with the same features as the Android build. The
# Kotlin bindings come from that release's sources jar (desktop/sdk), so the
# two must match or UniFFI refuses to load the library.
#
#   desktop/scripts/build-sdk.sh --print-commit   # just print the SDK commit
#   desktop/scripts/build-sdk.sh <out-dir>        # build and copy the library there
#
# Needs git, a Rust toolchain and, on Windows, MSVC build tools and NASM.
set -euo pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
version=$(sed -nE 's/^matrixRustSdk = "([^"]+)".*/\1/p' "$root/gradle/libs.versions.toml")
[ -n "$version" ] || { echo "matrixRustSdk version not found in libs.versions.toml" >&2; exit 1; }

# Same features matrix-rust-components-kotlin uses for the sdk-android release
# (xtask's default for the full SDK, on top of the crate's default features).
features="sentry,experimental-x509-identity-verification"

# matrix-rust-components-kotlin tags each release "sdk-v<version>" with the
# commit message "Bump SDK version to <version> (matrix-rust-sdk to <sha>)".
sdk_commit() {
    local tmp
    tmp=$(mktemp -d)
    git -C "$tmp" init -q
    git -C "$tmp" fetch -q --depth 1 https://github.com/matrix-org/matrix-rust-components-kotlin "refs/tags/sdk-v$version"
    git -C "$tmp" log -1 --format=%s FETCH_HEAD | sed -nE 's/.*matrix-rust-sdk to ([0-9a-f]{40}).*/\1/p'
    rm -rf "$tmp"
}

commit=$(sdk_commit)
[ -n "$commit" ] || { echo "Couldn't find the matrix-rust-sdk commit for sdk-v$version" >&2; exit 1; }

if [ "${1:-}" = "--print-commit" ]; then
    echo "$commit"
    exit 0
fi

out=${1:?usage: build-sdk.sh <out-dir> | --print-commit}
mkdir -p "$out"
out=$(cd "$out" && pwd)
work=${NECTAR_SDK_WORKDIR:-$root/desktop/build/matrix-rust-sdk}

echo "matrix-rust-sdk $commit (sdk-android $version), features: $features"
if [ ! -d "$work/.git" ]; then
    mkdir -p "$work"
    git -C "$work" init -q
    git -C "$work" remote add origin https://github.com/matrix-org/matrix-rust-sdk
fi
git -C "$work" fetch -q --depth 1 origin "$commit"
git -C "$work" checkout -q --force FETCH_HEAD

# A plain cdylib, as the Android build does (the crate also lists staticlib).
(cd "$work" && cargo rustc -p matrix-sdk-ffi --lib --release --features "$features" --crate-type cdylib)

case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*|Windows_NT) lib=matrix_sdk_ffi.dll ;;
    Darwin) lib=libmatrix_sdk_ffi.dylib ;;
    *) lib=libmatrix_sdk_ffi.so ;;
esac
cp "$work/target/release/$lib" "$out/"
echo "$commit" > "$out/matrix-rust-sdk.commit"
echo "Built $out/$lib"
