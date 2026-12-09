#!/usr/bin/env bash
# Runs the remix studio's device test on the running emulator, then pulls the exported files and the report.
# Usage (from android/): remix-e2e.sh <output dir>
set -u
out=$1; mkdir -p "$out"
adb logcat -c || true
./gradlew --no-daemon connectedOnlineDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.aimusicmaster.app.RemixStudioDeviceTest
code=$?
adb logcat -d -s RemixTest:I AndroidRuntime:E TestRunner:* > "$out/logcat.txt" || true
adb pull /sdcard/Android/data/com.aimusicmaster.app.debug/files/. "$out/" > /dev/null 2>&1 || true
cat "$out/remix-device-report.txt" 2>/dev/null || grep RemixTest "$out/logcat.txt" || true
ls -la "$out"
exit $code
