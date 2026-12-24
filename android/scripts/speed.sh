#!/usr/bin/env bash
# How fast the app is, against docs/budgets.md: cold starts, a project of a hundred thousand points opened, its map dragged
# about, the memory it takes. On the emulator or the phone that is connected:
#   scripts/speed.sh          builds and installs the app and its tests, measures, and prints a table (build/speed.txt)
#   scripts/speed.sh 20       with so many cold starts in place of ten
# It makes two projects (十万个点, 三十个点) and takes them away again; the user's own stay as they are. On a phone, close the
# other apps, take it off the charger and leave the screen on. The debug build is measured, slower than a release: compare
# numbers only with others of the same phone and build.
set -u
cd "$(dirname "$0")/.."
starts=${1:-10}
app=org.geocrew.android.debug
out=build/speed.txt
mkdir -p build
./gradlew -q :app:installDebug :app:installDebugAndroidTest || exit 1
adb logcat -c
adb shell am instrument -w -e speed true -e class org.geocrew.android.speed.SpeedTest "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee build/speed-test.txt
said=$(adb logcat -d -s GeoCrewSpeed:I | tr -d '\r' | sed -n 's/.*GeoCrewSpeed: *//p' | sed 's/=/: /')

# Cold starts: the first is thrown away, as the system has just installed the app. "Displayed" is the first picture on the
# screen, "Fully drawn" the projects there to be tapped (HomeScreen).
median() { sort -n | awk '{ v[NR] = $1 } END { if (NR) print (NR % 2 ? v[(NR + 1) / 2] : int((v[NR / 2] + v[NR / 2 + 1]) / 2)) }'; }
# "+1s234ms" as milliseconds
ms() { sed -n 's/^[^+]*+\(\([0-9]*\)s\)\{0,1\}\([0-9]*\)ms.*/\2 \3/p' | awk '{ print NF == 2 ? $1 * 1000 + $2 : $1 }'; }
for i in $(seq 0 "$starts"); do
  adb shell am force-stop "$app"
  sleep 1
  [ "$i" = 1 ] && adb logcat -b system -c
  adb shell am start -W -n "$app/org.geocrew.android.MainActivity" > /dev/null
  sleep 3
done
log=$(adb logcat -b system -d | tr -d '\r')
shown=$(echo "$log" | grep "Displayed $app/" | ms | median)
ready=$(echo "$log" | grep "Fully drawn $app/" | ms | median)

{
  echo "$(adb shell getprop ro.product.model | tr -d '\r'), Android $(adb shell getprop ro.build.version.release | tr -d '\r'), $(git rev-parse --short HEAD), debug build"
  echo "cold start, first picture: ${shown:-?} ms (median of $starts)"
  echo "cold start, projects there: ${ready:-?} ms (median of $starts)"
  echo "$said"
} | tee "$out"
grep -q '^OK' build/speed-test.txt && [ -n "$ready" ]
