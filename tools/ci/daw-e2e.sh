#!/usr/bin/env bash
# Runs the multitrack studio's and the scale editor's device tests on the running emulator, then pulls the exports and the report.
# Usage (from android/): daw-e2e.sh <output dir>
set -u
out=$1; mkdir -p "$out"
adb logcat -c || true
./gradlew --no-daemon connectedOnlineDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.aimusicmaster.app.DawDeviceTest,com.aimusicmaster.app.MusicDeviceTest
code=$?
adb logcat -d > "$out/logcat-full.txt" || true
grep -E "MusicUi|MusicTest|MusicPlayer|MusicScreen|DawTest|DawSession|DawPlayer|DawRecorder|DawStore|DawExport|AndroidRuntime|F/|lowmemorykiller|OutOfMemory|TestRunner" \
  "$out/logcat-full.txt" > "$out/logcat.txt" || true
echo "----- studio / crash lines from logcat -----"; grep -vE "TestRunner: (started|finished)" "$out/logcat.txt" | tail -150
# the test APK is uninstalled at the end (its own files go with it); the exports saved to Music / Movies stay
adb pull "/sdcard/Music/AI Music Master/." "$out/" > /dev/null 2>&1 || true
adb pull "/sdcard/Movies/AI Music Master/." "$out/" > /dev/null 2>&1 || true
adb pull "/sdcard/Download/AI Music Master/." "$out/" > /dev/null 2>&1 || true
# the report lines are also logged (tag DawTest / MusicTest): rebuild the report from logcat
grep -E " (DawTest|MusicTest) *: " "$out/logcat-full.txt" | sed -E 's/^.* (DawTest|MusicTest) *: //' > "$out/daw-device-report.txt" || true
cat "$out/daw-device-report.txt"
ls -la "$out"
if [ $code -eq 0 ]; then
  # this job has the separator and the MP3 encoder: those steps must really have run
  grep -q "separation of a 5 s clip" "$out/daw-device-report.txt" || { echo "separation did not run"; exit 1; }
  grep -q "export MP3" "$out/daw-device-report.txt" || { echo "MP3 export did not run"; exit 1; }
  grep -q "screens: new project" "$out/daw-device-report.txt" || { echo "studio screen test did not run"; exit 1; }
  grep -q "MP3 export (Music" "$out/daw-device-report.txt" || { echo "melody MP3 export did not run"; exit 1; }
  grep -q "screens: scales" "$out/daw-device-report.txt" || { echo "scale editor screen test did not run"; exit 1; }
fi
exit $code
