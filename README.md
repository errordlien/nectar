# Nectar

A self-hosted, unified Matrix client for Android: one inbox and one contact
list across WhatsApp, Signal, Telegram and native Matrix (via mautrix
bridges), with send-later and call redirect.

Built on [matrix-rust-sdk](https://github.com/matrix-org/matrix-rust-sdk) and
Jetpack Compose. See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the plan.

## Status

Foundation: OAuth (Matrix Authentication Service) or password login to a homeserver, encrypted session storage, sync.

## Building

Requires JDK 17+ and the Android SDK (API 37).

```sh
./gradlew assembleDebug
```

The debug APK lands in `app/build/outputs/apk/debug/`. CI builds it on every PR.

## Installing on your phone

Every push to `main` publishes a signed test build to the rolling
[**nightly** release](https://github.com/errordlien/nectar/releases/tag/nightly).
Tags like `v0.2.0` publish a normal release. Every build is signed with the
same key, so each one installs over the last without losing your login.

- Latest nightly: https://github.com/errordlien/nectar/releases/download/nightly/nectar.apk
- Latest tagged release: https://github.com/errordlien/nectar/releases/latest/download/nectar.apk

While the repository is private, these links only work in a browser signed in
to GitHub with access to it.

1. Open the link on your phone and download `nectar.apk`.
2. Tap the download. Android asks you to allow installs from your browser
   (or Files app) the first time; allow it and go back.
3. Tap **Install** (or **Update**). Play Protect may warn about an unknown
   developer: choose **More details → Install anyway**.

### Auto-updates with Obtainium

[Obtainium](https://github.com/ImranR98/Obtainium) can check for new builds
and install them.

1. **Add app** → source URL `https://github.com/errordlien/nectar`.
2. While the repo is private, set **GitHub access token** to a fine-grained
   token with read-only *Contents* access to this repo.
3. For nightlies: turn on **Include prereleases** and set **Version
   detection** to **Use release date as version string** (the `nightly` tag
   never changes name, but its date does).
   For tagged releases only, leave both off.

Each release's notes list what's in it: every pull request merged since the
previous nightly (or, for a tag, since the previous tag), with the "What
changed" part of its description, plus any commits pushed without a PR.

Each release also lists the signing certificate's SHA-256, if you want to check it
(for example with AppVerifier).

### Signing key (maintainers)

The release workflow reads four repository secrets (Settings → Secrets and
variables → Actions):

| Secret | Value |
| --- | --- |
| `NECTAR_KEYSTORE_BASE64` | the PKCS#12 keystore, base64 on one line |
| `NECTAR_KEYSTORE_PASSWORD` | keystore password |
| `NECTAR_KEY_ALIAS` | key alias |
| `NECTAR_KEY_PASSWORD` | key password (same as the keystore password for PKCS#12) |

To make a new key:

```sh
keytool -genkeypair -keystore nectar.p12 -storetype PKCS12 -alias nectar \
  -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Nectar"
base64 -w0 nectar.p12   # paste into NECTAR_KEYSTORE_BASE64
```

Keep a backup of the keystore somewhere safe. If it's lost, phones must
uninstall Nectar (and log in again) to take builds signed with a new key.
Never commit it.

## Licence

AGPL-3.0. See [LICENSE](LICENSE).
