#!/usr/bin/env bash
# The tests that need a device, on the emulator that is running (CI: .github/workflows/android.yml): storage's, then the
# walks through the app (ADR 0016), whose pictures it takes off the emulator into build/walks, whether they passed or not.
#   scripts/device-tests.sh          both
#   scripts/device-tests.sh walks    the walks only; more arguments go to Gradle, as
#       -Pandroid.testInstrumentationRunnerArguments.class=org.geocrew.android.walk.pages.ProjectsWalk
# With PART=1 PARTS=2 the first half of both, and with PART=2 the other half: CI runs them side by side on two emulators.
# It changes the emulator's settings and deletes the projects on it.
set -u
cd "$(dirname "$0")/.."
only=${1:-all}
[ $# -gt 0 ] && shift
failed=0
share=()
[ "${PARTS:-1}" -gt 1 ] && share=("-Pandroid.testInstrumentationRunnerArguments.numShards=$PARTS" "-Pandroid.testInstrumentationRunnerArguments.shardIndex=$((PART - 1))")

# The system's own programs may answer late on a busy computer, while it starts most of all: from the start on, without a
# dialog about it, which would lie over the app in every walk (they put away one that came before this).
adb shell settings put global hide_error_dialogs 1

if [ "$only" != walks ]; then
  ./gradlew :storage:connectedDebugAndroidTest "${share[@]}" || failed=1
fi

# A phone's screen (360 by 780 dp), at two pixels a dp: enough to read, and quick to draw without a graphics card.
adb shell wm size 720x1560
adb shell wm density 320
adb shell rm -rf /data/local/tmp/walks

# A team's server on this computer, for the walks that need a team; the emulator reaches it at 10.0.2.2.
port=18600
server=$(mktemp -d)
(cd ../server && go build -o "$server/geocrew-server" ./cmd/geocrew-server)
"$server/geocrew-server" -addr "127.0.0.1:$port" -data "$server/data" -push=false -tls=off -join-per-minute 1000 > "$server/log" 2>&1 &
pid=$!

# Stopped in time for the pictures to be saved before CI gives up on the job.
timeout --kill-after=30 25m ./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.geocrewServer="http://10.0.2.2:$port" "${share[@]}" "$@" || failed=1

kill "$pid" 2>/dev/null
rm -rf build/walks
mkdir -p build
adb pull /data/local/tmp/walks build/walks || true
# What the walks noted about the words on the screen, and why those that failed did.
for f in build/walks/*/*/notes.txt; do [ -f "$f" ] && echo "== $f" && cat "$f"; done
for f in build/walks/*/*/FAILED.txt; do [ -f "$f" ] && echo "== $f" && head -c 9000 "$f" && echo; done
# How fast it is (docs/budgets.md), once, on the newest Android: the table is in the log.
if [ "${PART:-0}" = 1 ] && [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -ge 36 ]; then
  timeout --kill-after=30 9m bash scripts/speed.sh 5 || { failed=1; adb logcat -d -t 400 '*:W' | tail -120; }
fi
[ -f "$server/log" ] && [ "$failed" = 1 ] && tail -30 "$server/log"
exit "$failed"
