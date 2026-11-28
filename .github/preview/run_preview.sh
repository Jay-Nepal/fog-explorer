#!/usr/bin/env bash
# Runs the app on the CI emulator: downloads Singapore's streets, fakes a walk
# along real streets with mock GPS, and saves screenshots, a video and logs.
set -uo pipefail

PKG=com.jaynepal.fogexplorer
D=.github/preview
OUT=preview-out
mkdir -p "$OUT"

shot() { adb exec-out screencap -p > "$OUT/$1.png"; echo "screenshot: $1"; }
ui() { python3 "$D/ui.py" "$@"; }

adb logcat -c
adb install -r app/build/outputs/apk/debug/app-debug.apk
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION POST_NOTIFICATIONS; do
  adb shell pm grant "$PKG" "android.permission.$p" || true
done
adb emu geo fix 103.8198 1.3521

echo "== Launch"
adb shell am start -n "$PKG/.MainActivity"
sleep 30
shot 01_launch

echo "== Download streets"
ui tap id:downloadButton
for i in $(seq 1 60); do
  streets=$(ui text id:streetsText 2>/dev/null || true)
  status=$(ui text id:statusText 2>/dev/null || true)
  echo "[$i] $streets | $status"
  [[ "$streets" == *walked* ]] && break
  [[ "$i" == 4 ]] && shot 02_downloading
  sleep 10
done
sleep 8
shot 03_streets_ready

echo "== Plan a walk on real streets"
for f in streets.db streets.db-wal; do
  adb exec-out run-as "$PKG" cat "databases/$f" > "$OUT/$f" 2>/dev/null || true
done
python3 "$D/route.py" "$OUT/streets.db" "$OUT/route.txt" | tee "$OUT/route-summary.txt"
rm -f "$OUT/streets.db" "$OUT/streets.db-wal"

echo "== Start exploring and walk"
adb emu geo fix $(head -1 "$OUT/route.txt")
ui tap id:exploreButton
sleep 8
adb shell screenrecord --time-limit 175 --size 540x1200 /sdcard/walk.mp4 &
REC=$!
n=$(wc -l < "$OUT/route.txt")
i=0
while read -r lon lat; do
  adb emu geo fix "$lon" "$lat"
  i=$((i + 1))
  [[ $i == $((n / 2)) ]] && shot 04_walking
  sleep 1
done < "$OUT/route.txt"
sleep 8
shot 05_after_walk

echo "== Tap the street under you"
size=$(adb shell wm size | tail -1 | awk '{print $3}' | tr -d '\r')
w=${size%x*}; h=${size#*x}
adb shell input tap $((w / 2)) $((h / 2))
sleep 4
shot 06_street_info

wait $REC 2>/dev/null || true
sleep 3
adb pull /sdcard/walk.mp4 "$OUT/walk.mp4" || true

echo "== Stop and collect logs"
ui tap id:exploreButton || true
sleep 3
{ ui text id:streetsText; ui text id:areaText; ui text id:statusText; } > "$OUT/final_stats.txt" 2>&1 || true
cat "$OUT/final_stats.txt"
adb logcat -d | grep -iE "fogexplorer|maplibre|mbgl|AndroidRuntime|ExploreService" > "$OUT/logcat.txt" || true
adb logcat -d -b crash > "$OUT/crashes.txt" || true
echo "crash log lines: $(wc -l < "$OUT/crashes.txt")"
exit 0
