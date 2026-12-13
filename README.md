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

## Licence

AGPL-3.0. See [LICENSE](LICENSE).
