#!/usr/bin/env bash
# Runs the multitrack studio's device test on the running emulator, then pulls the exports and the report.
# Usage (from android/): daw-e2e.sh <output dir>
set -u
out=$1; mkdir -p "$out"
adb logcat -c || true
./gradlew --no-daemon connectedOnlineDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.aimusicmaster.app.DawDeviceTest
code=$?
adb logcat -d > "$out/logcat-full.txt" || true
grep -E "DawTest|DawSession|DawPlayer|DawRecorder|DawStore|DawExport|AndroidRuntime|F/|lowmemorykiller|OutOfMemory|TestRunner" \
  "$out/logcat-full.txt" > "$out/logcat.txt" || true
echo "----- studio / crash lines from logcat -----"; grep -vE "TestRunner: (started|finished)" "$out/logcat.txt" | tail -150
adb pull /sdcard/Android/data/com.aimusicmaster.app.debug/files/. "$out/" > /dev/null 2>&1 || true
cat "$out/daw-device-report.txt" 2>/dev/null || true
ls -la "$out"
if [ $code -eq 0 ]; then
  # this job has the separator and the MP3 encoder: those steps must really have run
  grep -q "separation of a 5 s clip" "$out/daw-device-report.txt" || { echo "separation did not run"; exit 1; }
  grep -q "export MP3" "$out/daw-device-report.txt" || { echo "MP3 export did not run"; exit 1; }
  grep -q "screens: " "$out/daw-device-report.txt" || { echo "screen test did not run"; exit 1; }
fi
exit $code
