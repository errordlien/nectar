# New versions of what Nectar uses

1. **Dependabot** (`.github/dependabot.yml`) looks for new versions every
   weekday at 5 am Brisbane time and opens a pull request once one is three days
   old. It covers the Matrix SDK, Element Call, the Android and desktop
   libraries, the Rust crates of the Windows call window, and the GitHub actions.
2. **CI** builds and tests both apps, as for any pull request.
3. **`merge-updates.yml`** merges the pull request if CI passed. It then runs CI
   on `main`, because two updates can each be fine and still not work together,
   and builds the nightly if that passes too. If CI failed on the pull request
   twice, it leaves a comment and the old version stays. If it fails on `main`,
   it opens an issue and publishes nothing.

It doesn't merge, and comments to say so:

- a new major version (libraries numbered by date don't count);
- a new minor version of Element Call, which is still 0.x, because no test places
  a real call;
- anything that changes `.github/workflows`, which GitHub doesn't let a workflow
  merge;
- anything that changes Nectar's own version, which would publish a release.

A pull request that someone has pushed to is theirs to merge.

A new version reaches people as a nightly. The next release has it too, once
someone raises `nectar` in `gradle/libs.versions.toml`.

## The Matrix SDK

Android's library comes from Maven, and Windows builds the same commit itself,
both from the one `matrixRustSdk` line. A new SDK gets two checks of its own:

- `desktop/scripts/check-sdk.sh` stops an SDK that can't work before the long
  builds start: one with no source to build Windows from, one that needs another
  JNA, or one that calls Android's certificate check differently. The last would
  compile and then fail to connect to anything.
- `desktop/scripts/live-test.sh` has two people swap encrypted messages on a real
  Synapse with `main`'s Nectar, then opens the same data with the new SDK and
  carries on. The SDK converts its databases when it opens them and can't go
  back, so a bad one would mean signing in again.

Both run on Linux. Nothing here tests the Android app on a phone, push, or
bridged chats.

JNA is left out of Dependabot, because it has to match the SDK; `check-sdk.sh`
says when to change it.

The `windows` crate is left out too: it has to be the version `webview2-com` is
built on. When an update to `webview2-com` fails to build, raise both.
