# Nectar architecture

Nectar is a self-hosted, unified Matrix client. Your homeserver plus mautrix
bridges do the network plumbing; Nectar's job is to make WhatsApp, Signal,
Telegram, SMS and native Matrix feel like one inbox with one contact list.

Android first. Status: login, sync, chat list and conversations, send-later,
call redirect and contact merging. Each feature section says what's built.

## Stack (versions checked 13 Dec 2026)

| Piece | Version | Why |
|---|---|---|
| Kotlin | 2.5.0 | Latest stable on Maven Central. |
| Android Gradle Plugin | 9.5.3 | Latest stable (9.6 is preview). Uses AGP 9's built-in Kotlin, so no `kotlin-android` plugin. |
| Gradle | 9.9.4 | Current release; AGP 9.5 needs ≥ 9.6.0. |
| Jetpack Compose BOM | 2026.12.00 | Compose 1.13 line, Material 3. |
| matrix-rust-sdk (`org.matrix.rustcomponents:sdk-android`) | see `gradle/libs.versions.toml` | Same Rust core as Element X. Handles E2EE, sliding sync, timelines, OAuth, delayed events. |
| compileSdk / targetSdk | 37 | Max API AGP 9.5 supports. |
| minSdk | 26 (Android 8.0) | Covers effectively all devices still in use; lets us use Keystore AES-GCM and java.time without desugaring. |

Licence: **AGPL-3.0**. matrix-rust-sdk is Apache-2.0, which is compatible.

## Why not fork Element X?

Element X Android is the obvious base, and we should borrow from it freely
(AGPL to AGPL is fine). But it's a large codebase built around Element's
product priorities, and Nectar's core idea (people, not rooms, as the primary
object) cuts across its whole room-list-centric architecture. Starting clean
on the same Rust SDK keeps the surface small and lets the contact graph be
first-class from day one. Revisit if the timeline/composer work proves too
heavy: lifting Element X's timeline module wholesale is a valid shortcut.

## Module layout

```
:app                 Compose UI, navigation, Activity, DI wiring
:core:matrix         Wraps matrix-rust-sdk: session lifecycle, sync, room access
```

Planned as features land:

```
:core:bridges        Bridge detection + per-network metadata (portal/ghost parsing)
:core:contacts       Contact graph: merged people, identifiers, local store (Room DB)
:core:calls          Call routing / redirect
:feature:inbox       Unified conversation list grouped by person
:feature:conversation  Timeline + composer (merged view across networks)
:feature:contacts    Contact list, merge/unmerge UI
```

Rule of thumb: only `:core:matrix` imports `org.matrix.rustcomponents.*`
directly. Everything else talks to Nectar's own interfaces, so the FFI can
churn (it does, weekly) without rippling through the UI.

## Foundation (this PR)

- `MatrixSessionManager` builds a `Client` per account with a SQLite store in
  `filesDir/sessions/<uuid>`, discovers simplified sliding sync (stable flag,
  else the unstable `org.matrix.simplified_msc3575` that Synapse sends), and does
  password login.
- `SessionStore` keeps the `Session` encrypted with an Android Keystore
  AES-GCM key in `noBackupFilesDir`, and stays current via the SDK's
  `ClientSessionDelegate` when tokens refresh.
- `MatrixPlatform.init` runs once in `Application.onCreate`: it calls the
  SDK's JNI `org.matrix.rustsdk.Android.init` (sets up rustls-platform-verifier
  so TLS uses the Android trust store) and `initPlatform` for logging.
- The Kotlin half of rustls-platform-verifier is our own copy in
  `:core:matrix` (`org.rustls.platformverifier.CertificateVerifier`), called
  from Rust over JNI. It differs from upstream by only checking revocation
  when the server staples OCSP: Android's checker calls certificates with no
  OCSP responder (all Let's Encrypt certificates since 2025) revoked, which
  showed up as "error sending request for url". It records the last refusal in
  `TlsDiagnostics` so the login error can say why. Re-check the JNI signature
  (`verifyCertificateChain(Context, String, String, String[], byte[], long,
  byte[][])`, `VerificationResult.code`/`message`) when `check-sdk.sh` says it may have
  changed.
- `Accounts` holds an `AccountSlot` for every Matrix login: a `SessionController`
  and session store of its own. All slots stay connected, `current` is the one on
  screen. Outside core an account goes by its Matrix user id, and `ChatKey`
  (account + room) is what notifications, calls and shortcuts are keyed by: two
  accounts can be in the same room. The first slot (`main`) keeps the file names
  it had before there could be several. All accounts share one push token or
  endpoint; each registers its own pusher, whose default payload names the slot.
- `SessionController` (app-scoped, not a ViewModel) owns one account's `Client` and
  its `SyncService` per process, serialising restore/login/logout behind a
  mutex. Sync runs in offline mode so it recovers by itself after outages.
- Restore uses the stored sliding sync version instead of re-discovering, so
  the app opens offline.

### Login (password and OAuth)

Sign-in is two steps. `MatrixSessionManager.discover` resolves the server
(.well-known or URL) and returns a `PendingLogin` saying which flows it
offers. The UI then shows "Continue in browser" when the server supports
OAuth (Matrix Authentication Service / next-gen auth, now in the spec as the
OAuth 2.0 API) and a username/password form when it supports password login.
Servers offering both get both, with OAuth first.

OAuth flow:

1. `Client.urlForOauth` registers Nectar with the server (dynamic client
   registration) and returns the authorization URL, opened in a Custom Tab.
2. The server redirects to `io.github.errordlien.nectar:/oauth-callback?...`.
   `MainActivity` (singleTask) receives it and passes it to
   `Client.loginWithOauthCallback` on the *same* client.
3. The session (with refresh token and OAuth data) is saved like a password
   session; token refreshes flow back through `ClientSessionDelegate`.

Client metadata lives in `OAuthClient`. The spec requires a native client's
redirect scheme to be its `client_uri` host reversed, so `client_uri` is
`https://errordlien.github.io/nectar` and the scheme is
`io.github.errordlien.nectar`. A unit test keeps the two (and the manifest)
in step. Moving to a custom domain means changing all three together, and
existing OAuth sessions keep working because the client ID is stored with
the session.

Limitations: if Android kills the process while the browser is open, the
pending client is lost and the redirect shows "please try again". Element X
has the same constraint. Account registration (`prompt=create`) and QR-code
login from another device are not wired up yet; the SDK supports both.

## Chat list and conversations

- `MatrixSession` (in `:core:matrix`) is what the signed-in UI gets from
  `SessionController.session`: the chat list, `openConversation(roomId)`, and
  a `MediaLoader`. It's created after `SyncService` is built and closed (with
  any open timelines) on logout.
- `RoomListRepository` wraps `RoomListService.allRooms()` with
  `entriesWithDynamicAdapters`: the SDK sorts by recency, pages (50 at a
  time, `loadMore()`), and filters (All/People/Groups/Unread/Favourites/
  Invites plus fuzzy name search). Diffs become `RoomSummary` rows, which
  already carry `isDirect` and `heroIds` for contact merging to key on.
- `ConversationTimeline` wraps the SDK `Timeline`: streamed diffs mapped to
  Nectar's own `TimelineEntry` model, back-pagination, Markdown text sending,
  reactions, delete, read receipts, and image/video/file upload. Sending uses
  the SDK send queue, so messages show immediately as local echoes and retry
  after going offline.
- Both lists stream eyeball-im style diffs; `ListDiff` applies them and is
  unit-tested without the FFI.
- Media is fetched through the SDK (authenticated media, E2EE decryption,
  disk cache) and decoded into a small in-memory bitmap cache; no image
  library yet.
- Send-later hooks in at `ConversationTimeline`: add a `schedule(text, at)`
  next to `sendText`, and a `TimelineEntry` kind for scheduled bubbles.

Not yet: replies/threads, edits, typing notifications, opening attachments
full-screen, accepting invites, notifications/push.

## Key features

### 1. Contact merging across bridges

**Problem.** One human shows up as several Matrix users:
`@whatsapp_61400000000:example.org`, `@signal_<uuid>:example.org`,
`@telegram_123:example.org`, plus maybe a real `@alex:matrix.org`. Each has
its own DM room.

**Signals we can use, strongest first:**

1. **Bridge identifiers.** mautrix bridgev2 bridges (WhatsApp, Signal, Meta,
   Google Messages, etc.) attach network identifiers to ghosts, e.g.
   `tel:+61400000000`, via Beeper-namespaced (`com.beeper.bridge.*`) fields on
   the ghost's profile/member state. Two ghosts sharing a phone number are the
   same person with high confidence. Exact field names must be checked against
   the bridge versions you run before we rely on them.
2. **Bridge provisioning API.** bridgev2 exposes `GetContactList` and
   `ResolveIdentifier` through its provisioning HTTP API. Nectar can pull each
   bridge's contact list (with phone numbers/usernames) directly, authenticated
   as the user. This is the most complete source and works before any DM exists.
3. **Room bridge state** (`m.bridge` / `uk.half-shot.bridge`, MSC2346) on
   portal rooms tells us which network a room belongs to and the remote
   channel id. Used to label conversations and to know which bridge to ask.
4. **Ghost MXID patterns** as a fallback (`@whatsapp_<number>` literally
   contains the phone number on the WhatsApp bridge).
5. **Android contacts** (opt-in `READ_CONTACTS`): match phone numbers/emails
   to bridge identifiers and pull a real name + photo.
6. **Manual merge/unmerge.** Always available, always wins.

**Built (contact merging PR).** Lives in `:core:matrix/contacts`
(not a separate `:core:contacts` yet; the pure parts have no FFI imports and
can move out unchanged).

- *Identities.* `ContactDirectory` takes every DM the chat list has loaded,
  finds the partner (`RoomSummary.dmPartner`: heroes minus MSC4171 service
  members and `@<network>bot` bridge bots) and guesses the network from the
  ghost id prefix on your own server (`whatsapp_`, `signal_`, `telegram_`,
  `meta_`, `gmessages_`, …).
- *Enrichment.* In the background (4 at a time, retried on failure) it reads
  the ghost's global profile over the client-server API. bridgev2 puts
  `com.beeper.bridge.identifiers` (e.g. `tel:+614…`) and
  `com.beeper.bridge.service` there (`event.BeeperProfileExtra` in mautrix-go).
  Both bridge options default to off. In each bridgev2 bridge's config set
  `matrix.ghost_extra_profile_info: true` (needs custom profile fields,
  MSC4133, on the homeserver) and `bridge.phone_numbers_in_profile: true`
  (otherwise `tel:` identifiers are stripped). Without them Nectar falls back
  to ghost ids, `m.bridge` state and name suggestions. When the profile
  doesn't name a network, it fetches the room's `m.bridge` /
  `uk.half-shot.bridge` state; WhatsApp portals' channel id is the contact's
  JID, which gives the number. The SDK can't do either itself: profiles come
  back without custom fields, and sliding sync only stores the state types it
  asked for.
- *Graph.* `ContactGraph` (pure, unit-tested) merges on shared `tel:`/`mailto:`
  identifiers and manual links, and never across a separation. Same display
  name on different networks (ignoring "(WA)"-style tags, case and accents),
  or a display name that is someone else's phone number, is only a
  *suggestion*. Names shared by more than 4 people ("Mum") aren't suggested.
- *Meta.* mautrix-meta is one bridge for Messenger and Instagram, and its
  ghosts (`meta_<id>`), profile (`facebookgo` / `facebook`) and portal state
  look the same for both, so those contacts are labelled "Meta". It exposes
  no phone numbers, so Meta contacts merge by name suggestion or by hand.
  Older Instagram-only bridges (`instagram_`) are labelled Instagram.
- *No limits on merging.* Any two contacts can be merged by hand, whatever
  network (two plain Matrix users included), and a person can hold any
  number of accounts. Same-name matches on the *same* network are never
  suggested (user's call), only merged by hand. The only cap is on
  *suggestions*: names shared by more than 4 people aren't suggested.
- *Decisions.* `MergeDecisions` is two sets of user-id pairs, links and
  separations, stored in the global account data event `app.nectar.contacts`.
  When that would pass 48 KB (servers commonly cap events at 64 KiB) it is
  split into `app.nectar.contacts.shard.N` events; the index carries a
  generation id that every shard repeats, shards are written first, and a
  reader that sees a mismatch (half-synced write) keeps its current copy
  (read-modify-write against the synced copy, re-read every 30 s so other
  devices' merges show up). Unmerge = separate from every other member and
  re-link the rest; "Not the same" on a suggestion = separate.
- *Your own names.* `ContactNames` holds the names you give people, in the
  global account data event `app.nectar.contact_names`:
  `{"version":1,"names":[{"name":"Mum","users":["@a:hs","@b:hs"]}]}`. Nothing
  is sent to a room, so nobody else sees them. It's separate from the links
  because older builds rewrite that event whole. `Person.name` is your name if
  there is one and `Person.networkName` is what their network says; finding
  someone in another app (calls) only uses the latter. Notifications and rings
  read the event straight from the store (`MatrixPush.named`), since they can
  come before the contact list is built. One event, so about 48 KB of names.
- *UI.* `ChatListGrouping` folds a person's DMs into one chat-list row at the
  position of their most recent chat, with summed unread counts and a
  "WhatsApp · Signal, latest on Signal" line. Tapping a merged row opens a
  network picker (most recent first); long-press opens the person sheet
  (accounts with Unmerge, "Merge with…"). A banner opens the suggestion
  review sheet.
- *Calls.* `ContactsCallBack` fills call redirect's `MatrixCallBack` hook:
  a bridged caller merged with a Matrix account gets "Call back on Matrix"
  (via Element X) or "Message on Matrix".

Not yet: a unified merged timeline (the picker stands in for it), the bridge
provisioning API, Android contacts, and contacts beyond
the rooms the chat list has paged in.

### 2. Send later

**Built (send-later PR).** `MessageScheduler` in `:core:matrix`
(`scheduling/`), exposed as `MatrixSession.scheduler`. It lives in
`:core:matrix`, not a separate `:core:scheduler`, because it calls the FFI
directly.

- **Server first (MSC4140).** `Room.sendDelayedEvent` hands the message to the
  homeserver, so it goes out with the phone off. Edit = cancel + re-schedule
  (delayed events can't be changed in place); cancel / send now use
  `Client.updateDelayedEvent`. MSC4140 is in the unstable spec (stable
  endpoints + `m.delayed_events` capability); Synapse needs
  `max_event_delay_duration` set in `homeserver.yaml`, and 1.157 added a
  per-user cap.
- **Encryption.** The SDK encrypts at scheduling time (checked in the
  26.12.02 FFI docs): anyone who joins before it fires can't read it.
- **Fallback: on this phone.** If the server refuses (`M_UNRECOGNIZED`,
  `M_MAX_DELAY_EXCEEDED`, cap hit, offline), the message is kept locally and
  `WorkDeviceScheduler` (`:app`) runs a WorkManager job at the send time. If
  the user allows exact alarms (`SCHEDULE_EXACT_ALARM`, off by default from
  Android 14), an alarm pulls the job forward through Doze. The Scheduled
  screen offers the permission only when something is held on the phone.
- **Local list.** The SDK has no "list my delayed events" call, so every
  scheduled message (either path) is kept in `filesDir/scheduled/<sha256(user)>.json`.
  Server-held ones drop off a minute after their send time.
- **Logout** cancels server-held messages and local jobs first.

Known gaps: messages go out as plain text (the SDK's Markdown helper returns
an opaque object, not JSON); text only, no attachments; scheduled messages
are shown in a strip above the composer and a Scheduled screen rather than as
in-timeline bubbles; a scheduled message created on another device isn't
listed.

### 3. Call redirect

"Call redirect" is still the working interpretation below; the user hasn't
pinned it down, so the pieces are kept separate enough to rework.

**What's built (first cut):**

- **Detection** (`:core:matrix` `calls/`). `CallWatcher` hooks the SDK's sync
  notification handler (`Client.registerNotificationHandler`), so it sees every
  event the user's push rules say should notify, without subscribing to every
  room. `CallNoticeParser` (pure Kotlin, unit tested) recognises mautrix
  bridgev2 call notices by Beeper's `com.beeper.action_message` `{"type":
  "call"}` extension plus the body: WhatsApp "Incoming call. Use the WhatsApp
  app to answer.", Signal "Incoming call" / "Call ended", Meta "Missed video
  call". In encrypted rooms the raw event may hide the extension, so the strict
  body patterns alone are accepted. MatrixRTC `m.rtc.notification` rings are
  surfaced too. The network comes from the ghost's localpart (`whatsapp_`,
  `signal_`, `meta_`, ...); WhatsApp ghosts named after a phone number give a
  number to call back on.
- **Ringing** (`:app` `calls/CallNotifier`). A `CallStyle` notification with a
  full-screen intent and the ringtone, looping until acted on or 45 s pass,
  then a missed-call notification. Falls back to a heads-up notification when
  Android 14+ has revoked full-screen intents.
- **Redirect** (`CallRedirector`, `IncomingCallActivity`). Each option is a
  `RedirectTarget`: answer in the network's own app (WhatsApp opens the
  contact's chat via `wa.me` when the number is known; other apps just open),
  call back by phone, open the chat in Nectar, or decline with a quick reply
  sent over the bridge. A Matrix call is answered in Nectar; see Matrix calls
  below.
- **Matrix call-back** (`ContactsCallBack`): a bridged caller merged with a
  Matrix account you have a chat with can be called back there, in Nectar.

**Limits:**

- With push set up (see Push below), calls ring while Nectar is closed too.
  Without push, it only rings while Nectar is syncing.
- Bridges must have call notices on (mautrix-whatsapp `call_start_notices`).
- Nothing can carry the audio itself: WhatsApp, Signal and Meta calls are
  end-to-end encrypted in their own apps.

**Not built yet:** choosing which of your devices rings for native Matrix
calls.

### Matrix calls (voice, video, screen sharing)

Matrix rooms only; bridges can't carry calls.

- **The call itself is Element Call**, the same web app Element X embeds
  (`element-call-embedded` from Maven Central, bundled, never loaded from a
  website). MatrixRTC is still changing, so following their releases beats a
  second implementation, and it keeps us compatible with Element's apps. The
  LiveKit SDKs also have no JVM desktop version.
- **`:core:matrix` `calls/MatrixCalls`** is shared by both apps. The SDK's
  widget driver sits between the page and Matrix: the page never sees the
  access token, and gets only the permissions Element Call needs.
  `readiness()` says whether a room can have calls: the homeserver must
  announce a LiveKit transport, the room mustn't be bridged, and you need the
  power level to send `org.matrix.msc3401.call.member`. New groups allow that
  for everyone; `allowCalls()` changes an older one.
- **`CallPage`** holds the scripts put into the page. Apps give it a
  `nectarHost` to talk to; everything else is common.
- **Android** (`:app` `calls/matrix`). `MatrixCallActivity` owns the call and
  shows the page in a WebView under `https://appassets.androidplatform.net`.
  `MatrixCallService` is the foreground service that keeps the microphone,
  camera and screen available behind other apps. WebView has no
  `getDisplayMedia`, so `ScreenCapture` sends the page JPEG frames (at most 15
  a second, the next only once the last is shown) and `CallPage.SCREEN_SHARE`
  makes a video track of them.
- **Windows** (`DesktopCalls`, `:media` `CallPageServer` and `CallWebView`).
  The page is served from 127.0.0.1 under a random path and shown with WebView2,
  the Edge engine in Windows, which brings its own screen picker. Compose has no
  web view, so `desktop/webview` is a small Rust library that puts one in a
  child window of Nectar's. It has its own thread, and moves to a hidden window
  while the call's chat isn't open. A child window covers anything Compose
  draws, so dialogs and menus come from `ui/Overlays.kt`, which hides the call
  while one is open. Without WebView2 the page opens in an Edge app window.
- **Drawing on and controlling a shared screen** (`ScreenSharing`, scripts in
  `SharePage`). Element Call has neither, so Nectar adds its own layer over the
  shared picture.
  - *Who is who:* asking, allowing and stopping travel as encrypted
    device-to-device messages (`io.github.errordlien.nectar.screen_share`), so
    Matrix proves the sender. The sharer answers only people in the call.
  - *Strokes and input* go over the call's LiveKit data channel, sealed with
    AES-GCM under a key made for that one viewer, with a counter against
    replays (`SharePackets`). Without that channel they go as device messages.
  - *Consent:* only the sharing app can start control. One person at a time,
    encrypted rooms only; it ends with the share, the call, or 12 seconds of
    silence.
  - *Windows* sends the input with `SendInput` (`desktop/webview`
    `control.rs`), checks every spot against what is shared, and refuses
    Nectar's own windows. `ShareWindows` is the always-on-top bar,
    `DrawingOverlay` the see-through window; neither is in the shared picture.
  - *Android* can draw and control, but not be controlled: that would need an
    accessibility service. `SharedDrawings` shows strokes over other apps.
- **Ringing** uses the same path as bridged calls. Declining tells the caller
  and your other devices; answering elsewhere stops the ring.
- **If an app dies mid-call**, the homeserver removes it from the call through
  delayed events (MSC4140), so Synapse needs `max_event_delay_duration` set.

### 4. Push notifications (Google FCM, or UnifiedPush)

Messages, invites and calls arrive while Nectar is closed. Google push (FCM) is
the default when the build carries a Firebase project and the phone has Play
services; a UnifiedPush app (ntfy etc.) is the alternative and the only option
on de-Googled phones. Users switch in Settings → Notifications.

**Google push (FCM):**

- The build reads `google-services.json` (`app/google-services.json`, or the
  `NECTAR_GOOGLE_SERVICES_JSON` CI secret) into `BuildConfig`; `GooglePush`
  initialises Firebase by hand, so there's no google-services plugin and a
  build without the file still works (UnifiedPush only). Token auto-init is
  off until the user is on Google push.
- The FCM token is the pushkey, under app id `app.nectar.android.fcm`. The
  gateway is the user's own Sygnal (Synapse can't talk to FCM, and only a
  server holding the Firebase service-account key can send). Default URL:
  the in-app setting, else `NECTAR_FCM_GATEWAY` (repo variable), else
  `<homeserver origin>/_matrix/push/v1/notify`, so a reverse proxy routing
  that path to Sygnal needs no app setup.
- Sygnal config: `apps: {app.nectar.android.fcm: {type: gcm, api_version: v1,
  project_id: …, service_account_file: …}}`. Sygnal flattens the
  notification into FCM data (`event_id`, `room_id`, `unread`, …), read by
  `PushPayload.fromData`; from there it's step 4 below via `NectarFcmService`.
- Firebase is proprietary, so an F-Droid build would need a flavour without
  it. Not done.

**UnifiedPush flow:**

1. `PushManager` (`:app/push`) picks a UnifiedPush distributor (ntfy, NextPush,
   Sunup, …). If the user has one default or only one installed, it's silent;
   otherwise the Notifications screen (chat list ⋮ menu) offers the chooser.
2. The distributor hands back an endpoint URL. Nectar probes
   `<endpoint origin>/_matrix/push/v1/notify`; if it answers
   `{"unifiedpush":{"gateway":"matrix"}}` (ntfy and most push servers do) that
   is the Matrix gateway, else UnifiedPush's public gateway
   (`matrix.gateway.unifiedpush.org`) is used.
3. `MatrixPush.registerPusher` (`:core:matrix/push`) sets an HTTP pusher on the
   homeserver with `format: event_id_only`, so neither the gateway nor the
   push server ever sees message content. Registration is repeated on every
   start, which repairs a pusher the server dropped.
4. A push carries `{room_id, event_id}`. `NectarPushService` wakes the app,
   `SessionController.awaitPush()` waits for the stored session to restore, and
   the SDK's `NotificationClient` (single-process mode, on the app's sync
   service) fetches and decrypts the event and applies push rules.
5. Calls go through `NotificationCalls.signalOf` (shared with the sync-side
   `CallWatcher`) into `CallNotifier`, so a bridged call rings exactly as it
   does with the app open; the same ring from push and sync is de-duplicated.
   Everything else becomes a per-room `MessagingStyle` notification
   (`MessageNotifier`), silent when push rules say so, never for the chat on
   screen, and cleared when the chat is opened or a badge-only push says
   everything was read.
   It has Reply and Mark as read. Mark as read clears it at once and sends the
   receipt for the newest message it showed (retried if that fails), so a
   message that arrives meanwhile stays unread and keeps its notification.

**Verification requests:** homeservers push for events in rooms only, never for
to-device messages, which verification requests are. So the device that asks
wakes the account's phones itself (`PhoneWaker`): it reads `GET /pushers` and
posts to each Nectar pusher's gateway, with `nectar_wake: verify` in the
`default_payload`, a made-up room (Sygnal drops a push without a room, event or
count) and no event. The phone (`VerificationWorker`,
`VerificationNotifier`) reconnects sync, waits for the real request and notifies
about that, so a forged push shows nothing. A phone that learns of the new device
and its request in one sync drops the request (the SDK does), so a new sign-in
also wakes phones before it asks, and asks again once after 12 seconds. Swarm
sends the same push. Element doesn't, so its requests wait until Nectar syncs.

**Self-hosting:** run ntfy (or any UnifiedPush server that is also a Matrix
gateway) and point the ntfy Android app at it; nothing else is needed. Synapse
must be able to reach the gateway URL.

**Not built yet:** conversation bubbles.

## Profiles

`core/matrix/profiles/`. A profile is a named view of one Matrix account's chats; the profile switcher lists every profile of every signed-in account, so "a profile with a different Matrix login" is simply a profile of another `AccountSlot`.

- **`ProfileSet`** (account data `app.nectar.profiles`): the profiles, and which of them show each *source*. A source not named there is shared by all, also by profiles added later. Chats are never assigned one by one, so new ones land in the right place.
- **`ChatSources`**: a source is a bridged account (`<bridge bot>|<login id>`), a whole network (when the bridge doesn't say whose chat it is) or `matrix`. mautrix bridges keep a "personal filtering space" per login; `BridgeSpaces` finds those by their `m.bridge` state (which sliding sync doesn't bring, so over plain HTTP) and follows the spaces inside them. A chat no space has yet shows wherever any account of its network does, until the next look.
- **`Profiles`**: one per `MatrixSession`. Which profile is active is this device's own choice, kept in the session's folder with the last known sources, so a cold or offline start hides the right chats at once.
- `RoomListRepository.state`/`favourites`, `ContactDirectory`, `MessageSearch` and `MatrixSession.scheduled` only give what the active profile shows, so screens don't filter for themselves. `everyProfile` is the unfiltered list. Hiding happens on our side, so the whole chat list is loaded for a profile that hides something.
- Notifications and calls arrive for every profile.
- `ProfileSwitcher` joins the profiles of all accounts into the list both apps show, opens a chat in a profile that has it (`reveal`), and names the profile in notifications. Android: `ui/profiles/`; Windows: `ui/Profiles.kt` and the button on the rail. Signed-in screens sit in `key(slot, profile)`, so no state crosses over.
- A group that two accounts on the same bridge are both in is one Matrix room, so it shows in both their profiles.

## Spaces

Groups of chats, from any mix of networks. They're Matrix spaces: a room that
only holds `m.space.child` state, one per chat. Nectar stores nothing itself,
so a space is on every device and in other Matrix apps.

- **`Spaces`** (core `spaces/`) watches the SDK's `SpaceService`, which learns
  about spaces from sliding sync. `SpaceTree` is the plain logic: nesting (two
  deep), what the chat list shows, unread counts, which spaces a profile sees.
- Your own spaces come first. Ones a bridge keeps (WhatsApp communities,
  Discord servers, its own list of your chats) are told apart by their
  `m.bridge` state and are read-only, because the bridge would undo a change.
- **The server can read a space's name and which chats are in it.** Matrix
  state events aren't encrypted. Nectar never writes `m.space.parent` into a
  chat, since everyone in that chat could read which space you filed it under.
- A linked person goes in or out with all their chats, and is in a space if any
  of their chats is.
- Ticking a chat shows at once (`SpaceEdit`), until sync brings it back or the
  server refuses.
- Picking a space narrows the chat list; a search still looks everywhere.
- Android has a Spaces button before the chat filters, and Spaces in a chat's
  long-press menu. Windows has them on the rail under the networks, and Spaces
  in a chat's right-click menu.
- On Windows' rail a network is a round logo and a space is a square, under
  their own headings. A bridge also keeps a space with all the chats of an
  account you signed in (`Space.account`), which is the network over again, so
  `SpaceTree.besideNetworks` leaves it out unless you have several accounts
  there. The groups inside it, such as WhatsApp communities, show under their
  network while that's open.

## Threads

Matrix threads: a reply carries the id of the message that started the thread.
They're encrypted in encrypted chats like any other message.

- **In the chat**, replies in a thread that came one after another are one row
  (`Threads.fold`, drawing only), and the message that started it shows how many
  replies it has. Around a found message they stay open, so the message shows.
- **A thread** is a second `ConversationTimeline` with `TimelineFocus.Thread`.
  Whatever is sent through it goes into the thread. Android opens it on top of
  the chat, Windows beside it. Messages can't be scheduled into a thread.
- **The list** (`ThreadList`) comes from the server, a page at a time. In a
  merged chat it covers every network.
- **Unread counts and read receipts stay per chat.** The SDK can count threads
  apart (`threadsEnabled`), but Nectar leaves that off: no list would show those
  counts yet, so a reply could go unseen.
- **Bridges** differ. "Reply in thread" is offered in plain Matrix chats, and
  where the bridge's `com.beeper.room_features` lists threads, or doesn't say but
  threads have come in. Elsewhere it would arrive as an ordinary reply. Threads
  that come in can always be opened.

## Synced settings

`core/matrix/settings/`. Some app settings follow the person's Matrix account to their other devices and to Honeycomb, Swarm and later Hive apps. The format and its rules are in Honeycomb's [SETTINGS-SYNC.md](https://github.com/errordlien/Honeycomb/blob/main/docs/SETTINGS-SYNC.md); `core/matrix/src/test/resources/settings-sync-vectors.json` is a copy of its test data.

- **`SettingsDoc`** is one account data event (`net.hive.settings.shared` or `.nectar`), where each setting carries its own time. **`SettingsSync`** keeps a copy per device, notices what the person changed by comparing with it (also changes made while Nectar was closed or offline), and puts back what another device overwrote. It asks the server only when the SDK's synced copy changed or something here did.
- **What syncs:** `SettingName` lists it. The app maps it in `Prefs.synced()`/`with()` (Android) and `GeneralSettings` (Windows, which has the theme, emoticons and read receipts).
- **What must not:** the server can read and change these settings. So nothing secret, nothing that protects from the server (previews in encrypted chats: turning previews on from elsewhere even turns those off), and nothing about one device (app lock, screen security, notifications, downloads).
- The settings are the whole app's, so with several logins they follow the account signed in longest (`Accounts.forSettings`). Settings from one account are never added to another.
- **Sync settings** turns it off per device, in Settings > Account on Android and Settings > General on Windows.

## Sharing into Nectar ("Share via")

Nectar is a share target for text, links, photos, videos and any file
(`ACTION_SEND` / `ACTION_SEND_MULTIPLE`, `*/*`, on `MainActivity`).

- `share/IncomingShares` reads the intent and copies the files into
  `cache/incoming-shares/` straight away: the sending app's read grant ends
  with the activity. Only `content://` URIs from other apps are accepted, so a
  crafted `file://` or our own FileProvider URI can't leak private files.
- Without a chosen chat, `ui/share/ShareScreen` ("Send to…") shows a
  Frequent row and every chat, searchable. Picking one opens the chat with the
  text in the composer and the files waiting in the message box
  (`ConversationViewModel.stageShare`, see "Attachments" below). Files go to the network
  new messages go to in a linked contact's chat.
- **Direct Share:** chat shortcuts (`shortcuts/ChatShortcuts`) carry the
  `app.nectar.category.SHARE_TARGET` category declared in
  `res/xml/share_targets.xml`, so Android's share sheet offers them. Picking
  one skips the picker (`EXTRA_SHORTCUT_ID` = `room:<id>`). Android 8-9 get the
  same through `androidx.sharetarget`.
- **Most shared people:** `share/ShareHistory` keeps a per-device score per
  room that halves every 14 days (`core share/ShareRanking`). The top 8, then
  favourites, then recent one-to-one chats are pushed as shortcuts
  (`share/DirectShare`) after start-up and after each share, and each share is
  reported with `reportShortcutUsed` so Android's own ranking learns too.
  Cleared on sign-out.

## Attachments, keyboard GIFs and stickers

Nothing is sent the moment it's picked. Files wait in the message box with a
preview until Send, and the text typed with them becomes the caption
(MSC2530). With several files, the caption and the reply go on the first.

- **Android:** every source (picker, "Share via", keyboard, paste, drag and
  drop) ends in `ConversationViewModel.pendingAttachments`, kept per room;
  `sendAttachments` sends them, and carries on if you leave the chat. Keyboards only offer GIFs and stickers to a
  Compose field built on `TextFieldState` with `Modifier.contentReceiver`
  (`ui/conversation/ComposerInput`), so the composer must stay on that API.
  The keyboard's read permission ends when its content object is collected,
  so it's held until the copy is done.
- **Photos and videos (Android):** `ui/conversation/MediaSheet` shows the camera
  first, then the phone's 300 newest photos and videos. Photo access is
  optional and asked for from the sheet; "Browse all" is Android's own picker,
  which needs none.
- **Camera (Android):** the sheet's first card is a live preview; tapping it
  opens Nectar's own camera (`ui/conversation/CameraScreen`, CameraX), laid out
  like WhatsApp's: newest photos above the shutter, gallery and switch camera
  beside it, Video and Photo below. Videos are 8-bit SDR at up to 1080p. Shots
  go to Nectar's cache, not the gallery, and carry no location. A recording cut
  short by leaving Nectar or by the app lock is kept.
- **The phone's camera app (Android):** a button in Nectar's camera opens it
  (`ui/conversation/PhoneCamera`) as the home screen would, so night mode, 4K
  and HDR work. Asking it for a single capture (`ACTION_IMAGE_CAPTURE`) doesn't:
  that takes either photos or videos, and can refuse HDR10. Opened normally it
  returns nothing, so on the way back Nectar attaches what's new in the
  gallery's DCIM folder, leaving out screenshots and raw files. It has no "done"
  button for us, so `PhoneCameraService` shows a "Back to Nectar" banner; Android
  hides that after a few seconds, which is why this isn't the default. It needs
  full photo access.
- **Turned photos (Android):** `ui/media/ImageOrientation` applies EXIF
  orientation, which `BitmapFactory` ignores, to everything Nectar draws and
  to the size sent with a photo.
- **Windows:** `ui/StagedFiles` does the same for uploads, drops, the GIF
  search and Ctrl+V of a picture or files.
- **Albums:** each file is its own message, because bridges don't carry Matrix
  galleries (MSC4274). Core's `PhotoAlbums` folds photos and videos one person
  sent within a minute of each other into one timeline row, which
  `ui/.../PhotoAlbum` draws as a grid on both platforms. Tap, reply, react,
  forward and delete still act on a single photo.
- **Viewing on Windows:** `ui/ImageViewer` opens a picture or video over the whole
  window (zoom, pan, step through the chat's loaded ones). It decodes in the app;
  only "Open in another app" hands the file to Windows.
- **GIFs from other networks are videos.** WhatsApp, Signal, Messenger, Discord
  and Telegram turn GIFs into MP4s, and the bridges pass them on as `m.video`
  with `fi.mau.gif` in the event's `info`. The SDK leaves that out, so
  `GifVideos` reads it from the raw event (`Attachment.isGif`). Up to 12 MB they
  play in the chat by themselves, on a loop and without sound.
- **Playing videos:** `ui/media/VideoPlayer` on Android (Media3 ExoPlayer) and
  `ui/VideoPlayer` on Windows (Compose Media Player, which uses Windows' own
  Media Foundation, so formats Windows can't play still need another app).
  Windows needs a file, so a decrypted copy sits in the temp folder while the
  video is open. Players must be closed before Nectar exits
  (`OpenVideo.closeAll`), or Windows reports a crash.
- **Videos without a picture:** many bridges attach none. Android shows the
  first frame of ones up to 12 MB; Windows shows the file's name instead.
- Keyboard stickers go out as images (`m.image`), not `m.sticker`. Scheduled
  messages are still text only.
- Android plays GIF and animated WebP through `ui/media/AnimatedImage`
  (Android 9+, up to 12 MB in the chat, any size full screen).

## Encryption: verification, recovery and key storage

Encrypted messages only decrypt once this device has the room keys. A new
login gets them by being verified (cross-signing) or by unlocking recovery,
so Nectar follows Element X's post-login flow (Element X is AGPL-3.0 like
Nectar; the flow and SDK settings are ported from
`RustMatrixClientFactory` and its session-verification feature):

- `ClientBuilder` (in `MatrixSessionManager.newBuilder`): auto-enable
  cross-signing and key storage (backups), download missing keys from key
  storage after a decryption failure, share room history on invite, and
  decrypt from any device (`TrustRequirement.UNTRUSTED`, Element X's default).
- `:core:matrix/security`: `SecurityManager` (device verification, recovery
  and key-storage state as one `StateFlow`; recover with recovery key or
  passphrase; set up or change recovery; turn off key storage; identity
  reset via password or the MAS browser approval) and `VerificationFlow`
  (the SDK's `SessionVerificationController` as a state machine for emoji
  verification of this device or of a contact, in either direction).
  It must listen before the first sync (`MatrixSession.start`): the SDK drops
  a request that arrives with nobody listening, and the server sends it only
  once. The SDK also drops a request from a device it doesn't know yet, which
  happens when Android had paused the app during that device's sign-in, so an
  unanswered request can be sent again (`askAgain`).
- `:app/ui/security`: `SecurityGate` wraps the signed-in UI. An unverified
  device gets "Confirm it's you" (another device / recovery key / reset /
  skip). Incoming verification requests from the user's other devices take
  over the screen. A banner asks to set up recovery, or to enter the key
  when key storage is out of sync. `SecuritySettingsScreen(session, onBack)`
  is the Settings entry point; `LocalSecurityActions` lets any screen open
  verification or verify a contact.
- Undecryptable messages show the SDK's UTD cause in plain words
  (`UtdReason`) with "Verify to decrypt" when verifying could help.

## App lock (Android)

`lock/` hides Nectar's screens until the phone's owner unlocks them (Settings > Privacy > App
lock, off by default). It asks for the phone's own fingerprint, face, PIN, pattern or password
through Android's prompt: `BiometricPrompt` from Android 11, the "confirm your PIN" screen before
that. Nectar has no PIN of its own, so there's nothing to store or reset. It protects against
someone holding your unlocked phone. It isn't encryption, and someone who knows the phone's PIN
can open it.

- `AppLock` decides when: on a cold start, and after the chosen time out of sight. Rotating
  doesn't count. A picker Nectar opened itself gets two minutes. It's plain Kotlin, with tests.
- `LockGate` takes the signed-in UI off the screen rather than covering it, because dialogs and
  the picture viewer are separate windows that would sit on top of a cover. Notifications,
  shortcuts and shares all enter through `MainActivity`, so a chat they ask for opens after
  unlocking. `LockCurtain` stops the old screen from being drawn for a frame on the way back.
- The recent apps preview is always hidden while the lock is on. Before Android 13 that blocks
  screenshots as well.
- Call screens aren't `LockableActivity`, so calls ring, can be answered and hand off to other
  apps while locked. They show who's calling, never messages.
- By default, while locked, message notifications show whose chat it is and a count, not the text, and
  drop Reply and Mark as read. That includes ones already in the shade when it locks, so it
  also locks on time in the background. The text doesn't come back after unlocking.
  "Message text in notifications" can also always show it, locked or not, or always hide it.
  Android Auto needs the text and Reply, so it can't read out hidden ones.

A new activity that shows chats or accounts must implement `LockableActivity` and show the lock.

## Post-quantum connections

Every connection Nectar makes offers X25519MLKEM768, a post-quantum key exchange
combined with the usual X25519, so traffic recorded today stays unreadable to a
future quantum computer. The server has to pick it; Honeycomb's checks page shows
whether yours does.

- **Matrix (the Rust SDK):** rustls with aws-lc-rs offers it, but last, because the
  SDK builds rustls without `prefer-post-quantum`. Servers that prefer it ask for
  it, at the cost of one extra round trip per new connection. Tested with nginx
  (OpenSSL 3.5) and Go's TLS, which Caddy and Traefik use.
- **Requests from Kotlin** (discovery, contacts, search, push setup, Honeycomb,
  maps, GIFs, updates): neither Android 17 nor Java 21 has it, so
  `net/PostQuantumTls` gives `HttpsURLConnection` a Conscrypt socket factory at
  startup. The platform still checks certificates; on Windows a thin wrapper
  translates the one word Conscrypt and Java don't share, or Java would refuse
  every TLS 1.3 server.
- **Calls and web sign-ins** use the system WebView or WebView2, which are Chromium.
- `PostQuantumTlsTest` reads the handshakes, so an update can't quietly drop it.

Not covered: end-to-end encryption itself (Olm and Megolm), which waits for the
Matrix spec ([matrix-spec#2491](https://github.com/matrix-org/matrix-spec/issues/2491)),
and push through Google or a UnifiedPush app, which make their own connections.

## Search

The chat list's search box finds chats and contacts by name, phone number,
email or Matrix id (`ContactSearch`), and messages by what they say
(`MessageSearch`, one per session). Message results merge two sources:

- **The SDK's index on the device**, which covers encrypted chats. New messages
  are indexed as they sync; `startIndexing()` fetches about the last three
  months of every chat in the background, at most once a day.
- **The homeserver's `/search`**, which covers all history but only of
  unencrypted chats. The search words go to your own homeserver. If the server
  has search turned off, the index alone still works.

Every word must appear and matches from its start. The index has no prefix
operator for single words, so `SearchQuery.prefixQuery` writes a term range.

On Windows the index is in memory and rebuilt at each start: the SDK names its
folders after room ids, whose `:` Windows doesn't allow.

A result opens its chat with a second, event-focused timeline around the
message (`openConversation(roomId, aroundEventId)`), shown instead of the live
one. Sending always goes through the live timeline and returns to it. Loading
that history needs the server. The index knows an edited message by its edit
event, so `MessageTarget.indexIn` falls back to the closest message in time.

### Inside one chat

`ChatSearch` (from `MatrixSession.chatSearch(rooms)`, one per open search)
searches one chat, linked rooms included, as a whole or by `ChatSection`:
images, videos, links, polls or pinned. Without a query it lists what's there.
Android opens it from the chat's search button and from **Media** in Chat info;
on Windows it's a panel beside the chat (Ctrl+Shift+F).

- Nobody can list an encrypted chat's media for us, so it goes back through the
  chat's own messages, up to 2,000 at a time, then asks whether to go on.
- **All** with a query first asks a `MessageSearch` limited to the chat's rooms
  (the server takes a room filter; the SDK's index doesn't, so other chats'
  results are dropped), then looks further back than the index goes.
- **Pinned** is the SDK's pinned-events timeline plus your own pins and the ones
  from WhatsApp and Signal (see [Pinned messages](#pinned-messages)), which are
  fetched one at a time.
- It opens its own live timeline, but the SDK shares each room's loaded history,
  so an open chat gets longer too while a search goes back through it.

### Swarm's projects

The same search finds the person's Swarm projects, docs and chats
(`core/matrix/swarm/`, `SwarmLibrary`, one per session). Honeycomb stores
those encrypted and can't search them, so Nectar downloads them with its Matrix
token, opens them on the device and searches there.

- It's offered only if the server has something from Swarm. Setting it up takes
  the recovery key once. That opens the Hive settings key, and Nectar keeps
  only the two keys derived from it for Swarm's files and their names
  (`SwarmKeys`, with the session), so it can't read Swarm's own secrets such as API keys.
- Downloads are kept as the server has them, still encrypted, and only changed
  ones are fetched again, at most every 30 seconds while searching.
- Docs are checked against the SHA-256 their project lists, because the server
  picks what it hands over. An item under another one's name doesn't open.
- Results open in a page to read. Changes are made in Swarm.
- Turning it off in Settings removes the keys and copies from the device.
  The setting and the turned-down offer are about one device, so they don't sync.
- Chats of the always-on assistant on the server aren't included: its container
  keeps those itself.

## Reactions

Any sent message can be reacted to, in every kind of chat. Android shows a few
emoji and a full picker on a long press; Windows when you point at a message.
Holding (Android) or pointing at (Windows) a reaction says who reacted.

- `EmojiCatalog` reads the emoji and their search words from
  `core/matrix/src/main/resources/app/nectar/emoji.txt`. Android leaves out
  the ones the phone can't draw.
- Bridges say what their network takes in `com.beeper.room_features`
  (`reaction`, `allowed_reactions`), which `ReactionRules` reads. Emoji the
  network doesn't take aren't offered. If it takes no reactions there's a
  note instead of a block, because some bridges leave the field out.
- Where a network allows one reaction per person, like WhatsApp, its bridge
  takes the earlier one back, so Nectar needn't.
- A network's own emoji arrives as an `mxc://` address and is shown as a picture.
  The SDK doesn't pass on its name.
- In a linked person's chat a reaction goes to the room the message is in.

## Mentions

Typing "@" in a chat's message box lists the people in it, most recent writers
first (core `mentions/`, `MentionPicker` in each app). `MentionDraft` keeps
track of which characters are a mention while the text changes around them.

- A mention goes out as a matrix.to link plus `m.mentions`. Both matter: the
  bridges turn the link into the network's own mention, and `m.mentions` is
  what notifies people on Matrix. Captions, edits and scheduled messages carry
  them too.
- Such a message's plain text holds the link as Markdown, as Element X's does.
  `Mentions.readable` turns it back into the name wherever it's shown.
- "@room" is offered where you may use it, in plain Matrix rooms and where the
  bridge passes it on. bridgev2 bridges say so themselves, in each room's
  `com.beeper.room_features` state (`formatting.at_room_mention`), so a new or
  changed bridge needs no Nectar release. For one that says nothing,
  `Mentions.canReachEveryone` goes by the network.
- `TimelineEntry.Message.mentionsMe` marks messages whose `m.mentions` names you or everyone,
  and both apps give those a different bubble colour in groups. The bridges put your
  Matrix id in `m.mentions`, so this and the push rules work the same there.
- Merged chats don't offer mentions: they're with one person.

## Pinned messages

`ConversationTimeline.setPinned` pins or unpins, and every message says whether
it `isPinned`. There are two kinds of pin:

- *For everyone*: `m.room.pinned_events`, in Matrix rooms where you're allowed to.
- *For you*: `core/matrix/pins/`, kept in account data (`app.nectar.pins.<room id>`,
  event ids only), so it follows you between devices. Used where the room doesn't
  let you pin, and in every bridged chat.

Bridged chats can't use the first kind. As of mautrix v26.12 no bridge passes a
Matrix pin on to its network ([mautrix/go#478](https://github.com/mautrix/go/pull/478)
proposes it), and most portals keep room state to the bridge or group admins.
The other way round, WhatsApp's and Signal's bridges post an `m.notice` ("Pinned
a message", as a reply to it); `PinNotices` reads those from the history as it
loads. Limits: a pin made while the chat is closed shows up once that part of the
history loads, and a pin that expires in the other app stays here until it's
unpinned, because the notice doesn't say how long it lasts.

## Translating messages (Android)

`app/translation/`, on the phone with Google's [ML Kit](https://developers.google.com/ml-kit/language/translation).
Hold a message for **Translate with Google**, or turn on **Auto-translate** for a
chat (its ⋮ menu, or Chat info). The translation shows under the original.

- `MessageTranslator` is the only file that touches ML Kit: detecting the
  language, translating, and the language files (about 30 MB each, fetched once
  after asking; English is built in). A pair without English in it needs both.
- `Languages.fromScript` recognises Chinese, Japanese and Korean by their
  characters, because the detector needs more text than most messages have.
  Characters without kana count as Chinese unless their sender writes Japanese.
  Romanised text (pinyin) can't be translated.
- `TranslationText` keeps links and line breaks as they were.
- `ChatTranslations` holds the open chat's translations, in memory only.
  Auto-translate does messages as they come on screen, skips your own, and only
  acts on a confident guess; asked by hand, it takes the best guess or asks.
- Which chats auto-translate (`AutoTranslateRooms`) and the language to translate
  to (`AppPrefs.translateTo`, else the phone's) are per phone, like the language files.

Limits: ML Kit is proprietary and sends Google usage figures (device, app,
languages, timings; not text) with no switch for it, which Settings > About
translation says. [Google's attribution rules](https://docs.cloud.google.com/translate/attribution)
decide the "Translate with Google" wording, the line under each translation and
the disclaimer. Chinese comes out Simplified. Windows doesn't have it: ML Kit is
only for phones.

## Bridge logins through Honeycomb

`core/matrix/honeycomb/`. On servers that run [Honeycomb](https://github.com/errordlien/Honeycomb), `Honeycomb.discover()` finds its client API at `<homeserver>/_honeycomb/client/v1`, or where `/.well-known/matrix/client` says (`net.hive.honeycomb.api`), and Settings shows **Bridges** (Windows: in the menu). Every call carries the session's own Matrix access token; Honeycomb checks it with Synapse and forwards the mautrix bridgev2 provisioning API (v3) as that person.

- `BridgeLogin.kt` parses `whoami` (flows, accounts and their state) and login steps (`user_input`, `cookies`, `display_and_wait`, `complete`).
- `BridgeLoginSession` walks one login as a `StateFlow`; display steps (QR, pairing code) are long polls that run until the bridge moves on.
- `CookieCollector` fills a cookie step from cookies, localStorage keys and request headers, by each field's sources, and parses a pasted cURL command or Cookie header (same rules as Honeycomb's web page).
- `BridgeAlert` reads the details Honeycomb adds to its messages when a bridge signs someone out or stops (`net.hive.honeycomb.bridge_alert`), and only believes them from `@honeycomb-service` on the person's own server. They arrive as ordinary messages, by push or sync, with `PushNotification.Message.bridgeAlert` set. On Android `BridgeAlertNotifier` shows one notification per bridge account in a channel of its own, and its button opens the bridges and starts that login. When the problem is over the notification says so quietly, if it's still there.
- Android `ui/bridges/WebSignInActivity` opens the step's URL (with its user agent) in a WebView, clears old web cookies first, and reads only what the step names: `CookieManager` for its domains, the listed localStorage keys, and headers of requests matching `request_url_regex` (from `shouldInterceptRequest`, which doesn't change the request). Once every required field is filled it returns the values and the login continues. Paste is a fallback.
- Windows has no web view Nectar can read cookies from, so cookie logins open the page in the browser and take a pasted "Copy as cURL".
- QR codes are drawn with ZXing core.
- `LeftoverChats` (Windows: **Bridges > Find old chats**) finds the chats that accounts you've signed out of left behind, and leaves the ones you pick. Connecting an account as a new one instead of signing in to the old one makes the bridge start over with new chats, and by default it never cleans up the old ones. A chat is left behind only if none of its `m.bridge` events names an account that `whoami` still lists (`channel.fi.mau.receiver`) and it isn't in the space of one that is (`space_room`; an update can change an account's id). Rooms bridged by another server are never listed, nor are an unknown bridge's while any of yours doesn't answer. When it can't be sure, it says so and ticks nothing. Old and new chats aren't merged: old contacts often carry no number, so only names could match them, and both hold much of the same history.

## Windows desktop app

`desktop/` is a separate Gradle build (`./gradlew -p desktop …`) so it needs
no Android SDK, using Compose Multiplatform 1.13 for the UI.

```
desktop/sdk    matrix-rust-sdk's Kotlin bindings, compiled for the JVM
desktop/core   :core:matrix's own sources (no copy), minus four Android-only files
desktop/update in-app updates: check, verify, install
desktop/app    Compose desktop UI, tray, notifications, DPAPI session store, packaging
```

**The SDK on Windows.** matrix-rust-sdk only ships Android binaries. The
UniFFI-generated Kotlin inside `sdk-android-<version>-sources.jar` is plain
JNA apart from picking Android's SystemCleaner, which `desktop/sdk` patches to
`java.lang.ref.Cleaner` while unpacking. The native half,
`matrix_sdk_ffi.dll`, is built by `desktop/scripts/build-sdk.sh` from the
matrix-rust-sdk commit named in matrix-rust-components-kotlin's `sdk-v<version>`
tag, with the same features (`sentry,experimental-x509-identity-verification`).
UniFFI checksums every function when the library loads, so a mismatch fails
the smoke test (`desktop/sdk` NativeSdkSmokeTest) rather than at runtime.
Bumping `matrixRustSdk` in the version catalog updates both halves.
New versions arrive and get tested by themselves: see [UPDATES.md](UPDATES.md).

**Shared code.** `desktop/core` compiles `core/matrix/src/main/kotlin` and its
unit tests directly. Only `KeystoreSessionStore`, `MatrixPlatform` and the two
rustls/JNI shims are excluded; everything else must stay free of `android.*`
(Android-only APIs belong in `:app` or behind an interface like
`SessionStore` or `DeviceScheduler`). `SessionController` moved from `:app` to
`:core:matrix` for this.

**Shared screen code.** `ui/` holds Compose code that both apps build, the same
way `desktop/core` shares the Matrix layer: `app/` and `desktop/app` each add
`ui/src/main/kotlin` to their sources, so there is no extra module. Only code
that both platforms can compile goes there (no `android.*`, no `java.awt`);
where a platform has to differ, the shared part takes it as a parameter. The
two apps keep their own layouts: tabs on a phone, a network rail and side panes
on Windows. Start new screen pieces in `ui/` unless they only make sense on one
of them. Its tests are in `ui/src/test` and run in both apps' test runs.

**Platform pieces in `desktop/app`:**

- Session store: DPAPI (`CryptProtectData`, tied to the Windows user), in
  `%LOCALAPPDATA%\NectarData` (moved from `%APPDATA%\Nectar`, which can roam); caches and rotated SDK logs in `%LOCALAPPDATA%\Nectar`.
- OAuth/SSO: a loopback redirect (`http://127.0.0.1:<random port>/oauth-callback`,
  RFC 8252 §7.3) instead of Android's private-use URI scheme. The browser is
  the user's default one.
- Send later: server-held (MSC4140) messages work as on Android. On-device ones
  are timers that run while Nectar is open or in the tray, and go out at the
  next start if Nectar was closed.
- Notifications: sync-based (`MatrixPush.watchSync`) Windows notifications
  while Nectar runs. No push service exists for desktop apps.
- Packaging: jpackage via Compose (`packageMsi`, `packageExe`), per-user
  install, bundled JDK 21 runtime, fixed upgrade UUID so MSIs upgrade in place.
  Not code-signed.

**In-app updates** (`desktop/update`, `DesktopUpdates`, `ui/Updates.kt`):

- release.yml adds `nectar-windows.json` (version, build, channel, SHA-256, size) and a
  signature over it, made by `.github/scripts/SignUpdate.java` with the APK's
  signing key. They're uploaded after the MSI, so a half-built release is never
  offered.
- The app is built with `-Pnectar.updateChannel`; without it (PR and local
  builds) updates are off. It accepts only a higher build number, on its own channel,
  signed by the certificate pinned in `DesktopUpdates`, and re-hashes the MSI
  just before installing. A new signing key therefore needs one manual install.
- Files in use can't be replaced, so `install-update.ps1` outlives the app: it
  waits for Nectar to exit, runs the MSI per-user into the same folder, and
  opens Nectar again, whether or not the install worked.
- Downloads and logs (`update.log`, `install.log`) are in
  `%LOCALAPPDATA%\NectarUpdates`, outside the install folder.
- `desktop/scripts/test-update.ps1` does a real old-to-new update in CI when a PR
  touches any of this.

Not ported yet: call redirect (no native apps to hand off to), voice recording,
location picker map, polls creation, Direct Share/Android Auto, emoji device
verification (recovery key works), room details/settings, contacts screen.

## Open questions

1. What exactly do you want "call redirect" to do? (Interpretation above; a first cut is built.)
2. Which bridges are you running today, and are they all bridgev2 (mautrix-go
   megabridge) versions? That decides how much contact data we get for free.
3. Is your homeserver on MAS/OAuth login? If so, OAuth login jumps to the top
   of the list.
4. Push: Google (FCM) and UnifiedPush are both built (see above).

## Sources

- AGP release notes: https://developer.android.com/build/releases/gradle-plugin
- AGP built-in Kotlin: https://developer.android.com/r/tools/built-in-kotlin
- Compose BOM: https://developer.android.com/develop/ui/compose/bom
- matrix-rust-sdk Android bindings: https://central.sonatype.com/artifact/org.matrix.rustcomponents/sdk-android
- mautrix bridgev2 API: https://pkg.go.dev/maunium.net/go/mautrix/bridgev2
- MSC4140 delayed events: https://github.com/matrix-org/matrix-spec-proposals/pull/4140
- UnifiedPush Android connector: https://unifiedpush.org/kdoc/connector/
- UnifiedPush Matrix gateway discovery: https://unifiedpush.org/users/gateway/
- Synapse 1.157.0 notes: https://github.com/element-hq/synapse/releases/tag/v1.157.0
