#!/usr/bin/env bash
# Runs LiveServerTest against a real Synapse: two people sign in and swap
# encrypted messages with one copy of Nectar, then a second copy opens the
# same data and carries on. With an older copy as the first, that shows an
# update of the Matrix SDK leaves existing sign-ins working. Last, a new sign-in
# asks a phone to verify it, with Nectar open there, closed, and woken by a push.
#
#   desktop/scripts/live-test.sh <old checkout> <old library dir> <new checkout> <new library dir>
#
# The library folders hold what build-sdk.sh builds. Needs Docker.
set -euo pipefail

old=$(cd "$1" && pwd) old_lib=$(cd "$2" && pwd) new=$(cd "$3" && pwd) new_lib=$(cd "$4" && pwd)
here=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
data=$(mktemp -d)
compose() { docker compose -f "$here/live-test/docker-compose.yml" "$@"; }

cleanup() {
    status=$?
    [ $status -eq 0 ] || compose logs --tail 60 || true
    compose down -v >/dev/null 2>&1 || true
    rm -rf "$data"
    exit $status
}
trap cleanup EXIT

compose up -d
for _ in $(seq 1 60); do curl -fs http://localhost:18450/health >/dev/null && break; sleep 1; done
curl -fsS http://localhost:18450/health >/dev/null
for who in alice bob carol dave erin frank; do
    compose exec -T synapse register_new_matrix_user -c /live-test/homeserver.yaml \
        -u "$who" -p "$who-password" --no-admin http://localhost:8008 >/dev/null
done

# run <step> <tests> <checkout> <library dir> [how many tests]
run() {
    echo "== $2 (sdk-android $(sed -nE 's/^matrixRustSdk = "([^"]+)".*/\1/p' "$3/gradle/libs.versions.toml"))"
    (cd "$3" && NECTAR_LIVE_STEP=$1 NECTAR_LIVE_DIR=$data NECTAR_SDK_LIB_DIR=$4 \
        ./gradlew -p desktop :core:test --rerun --tests "*LiveServerTest.$2" --stacktrace)
    grep -q "tests=\"${5:-1}\" skipped=\"0\" failures=\"0\" errors=\"0\"" "$3"/desktop/core/build/test-results/test/*LiveServerTest.xml \
        || { echo "::error::$2 didn't run" >&2; exit 1; }
}
run first signInAndTalk "$old" "$old_lib"
run upgrade existingSignInStillWorks "$new" "$new_lib"
run verify "verify*" "$new" "$new_lib" 4
echo "Existing sign-ins carry on after the update, and new ones can be verified."
