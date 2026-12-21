`matrix_sdk_ffi.dll` goes here. It's built from the matrix-rust-sdk commit
behind the `matrixRustSdk` version in `gradle/libs.versions.toml` by
`.github/actions/windows-build` in CI (cached there, not uploaded), and isn't
committed. To run the app from source, build it with
`desktop/scripts/build-sdk.sh` and drop it in here.
