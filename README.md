# Nectar

A self-hosted, unified Matrix client for Android and Windows: one inbox and one contact
list across WhatsApp, Signal, Telegram and native Matrix (via mautrix
bridges), with send-later and call redirect.

On Android, messages can be translated on the phone. Translation is powered by
[Google Translate](https://cloud.google.com/translate), through ML Kit.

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
Tags like `v0.0.1` publish a normal release (see [Versions](#versions)). Every build is signed with the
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
2. For nightlies: turn on **Include prereleases** and set **Version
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

## Versions

Android and Windows share one version, `nectar` at the top of
[gradle/libs.versions.toml](gradle/libs.versions.toml). Its major number is kept
the same as [Honeycomb](https://github.com/errordlien/Honeycomb)'s. Nightlies add
their build number, like `0.0.1-nightly.133`.

To release, raise that version and merge it. Once `main` has built, the release
workflow tags it, builds it and publishes it with notes and downloads. Nightlies
keep the last released version's number until the next raise.

Windows builds used to be numbered 1.0.x and restarted at 0.0.1. Phones and
updates go by the build number, which never restarted.

## Installing on Windows

The Windows app shares the Android app's Matrix layer (login, sync, contact
merging, send-later, encryption) with a desktop UI: chats on the left, the
conversation on the right, notifications while it runs (it stays in the system
tray when you close the window).

Every push to `main` adds two installers to the same nightly release, a few
minutes after the APK:

- `nectar-windows.msi`: the usual Windows installer. A newer one upgrades in place.
- `nectar-windows-setup.exe`: the same app as a setup program.

Both install for your user only (no admin needed). They aren't code-signed
yet, so Windows SmartScreen says "Windows protected your PC": choose
**More info → Run anyway**.

#### Updates

Nectar for Windows updates itself. It checks the release every few hours,
downloads a newer build in the background, pops up a notification and shows
**Restart to update** at the top of the window. That closes Nectar, installs the
new version and opens it again, with no installer to click through. **Settings →
Updates** has the version and "Check now".

Not on Windows (yet): ringing for calls on bridged networks, Android Auto, share sheet, voice
recording, and notifications while Nectar is fully closed (desktop apps get
no push; keep it in the tray).

### Building the Windows app

The desktop app is its own Gradle build in `desktop/` (no Android SDK needed):

```sh
desktop/scripts/build-sdk.sh desktop/app/resources/windows-x64   # Rust SDK, once per SDK version
cargo build --release --manifest-path desktop/webview/Cargo.toml  # calls inside the window; copy the DLL next to the SDK
./gradlew -p desktop :app:run                                     # run from source
./gradlew -p desktop :app:packageMsi                              # installer (on Windows)
```

`build-sdk.sh` needs Rust and, on Windows, Visual Studio's C++ build tools and
NASM. CI ([the windows-build action](.github/actions/windows-build/action.yml),
used by PR checks and releases) builds the DLL once per SDK version and caches it. See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#windows-desktop-app).

## Voice, video and screen sharing

Matrix chats, one-to-one or group, have call buttons in both apps, and Nectar
rings when someone calls. Calls are end-to-end encrypted in encrypted rooms and
work with Element X and Element Web. Bridges can't carry calls, so WhatsApp,
Signal and the rest still open in their own apps.

Your homeserver needs a LiveKit server for this and has to announce it to apps;
Honeycomb is meant to set that up for you. Until then Nectar says calling isn't
set up. To do it by hand, follow Element Call's
[self-hosting guide](https://github.com/element-hq/element-call/blob/livekit/docs/self_hosting.md).

- **Screen sharing:** in the call, press the share button. On Android 14+ you
  can share one app instead of the whole screen. Android shares the picture
  only, not the phone's sound.
  On Windows you pick a whole screen or a single window.
- **Drawing on a shared screen:** press Draw next to the shared picture. The
  person sharing sees it on their own screen and can clear it or turn it off.
  Drawings fade after 10 seconds. To see them on a phone you share, allow
  Nectar to display over other apps; it asks the first time.
- **Controlling a shared PC:** press "Ask for control", or the person sharing
  presses "Give control" on their sharing bar. Nobody gets control without a
  yes on the shared PC. One person at a time, only in encrypted chats, and only
  what is shared: share a window and they can reach only that window. They can
  never click or type in Nectar. Using your own mouse pauses them;
  Ctrl+Shift+F12 or the sharing bar stops them. You can control a PC from a
  phone too.
- **What it can't do:** nobody can control a shared phone, Windows doesn't let
  anyone control programs run as administrator, and drawing and control work
  only between Nectar users. Someone in Element sees the shared screen, not the
  drawings.
- **Leaving the call screen on Android** shrinks the call to a small window.
  Closing that window hangs up.
- **On Windows** the call shows inside Nectar, above the chat's messages, and
  carries on when you open another chat. It uses WebView2, which is part of
  Windows 11 and nearly every Windows 10; without it the call opens in a
  separate Edge or browser window.
- **Older groups** may only let admins join calls. Nectar offers admins to open
  them to everyone; groups made in Nectar from now on already are.

## Connecting WhatsApp, Signal, Messenger and more

If your server runs [Honeycomb](https://github.com/errordlien/Honeycomb), open **Settings > Bridges** (on Windows, **Bridges** in the menu) to connect your other chat apps. WhatsApp and Signal show a QR code or a pairing code. Messenger, Instagram and LinkedIn open their own sign-in page inside Nectar on Android, and Nectar hands the login to your server once you're in. On Windows, sign in in your browser and paste a "Copy as cURL" of one of the site's requests.

If a bridge signs you out or stops working, Honeycomb sends you a message and your phone shows a notification. **Sign in again** on it goes straight to that bridge's login. It has its own **Bridge problems** category in Android's notification settings. Windows shows the message without the button.

## Licence

AGPL-3.0. See [LICENSE](LICENSE). The apps include
[Element Call](https://github.com/element-hq/element-call), also AGPL-3.0, and
on Windows Microsoft's WebView2 loader (BSD-3-Clause).
