#!/usr/bin/env bash
# AI Singer on the emulator with the real engines: one-time model download from Settings (network on), then the
# singer device test in airplane mode; pulls the songs and the report.
# Usage (from android/): singer-e2e.sh <output dir>
set -uo pipefail
out=$1; mkdir -p "$out"
APP=com.aimusicmaster.app.offline.debug
RUNNER=$APP.test/androidx.test.runner.AndroidJUnitRunner
APK=app/build/outputs/apk/offline/debug/app-offline-debug.apk
TEST_APK=app/build/outputs/apk/androidTest/offline/debug/app-offline-debug-androidTest.apk
adb install -r -t "$APK" || exit 1
adb install -r -t "$TEST_APK" || exit 1
adb shell pm grant $APP android.permission.POST_NOTIFICATIONS 2>/dev/null
adb shell cat /proc/meminfo | head -2
adb shell am instrument -w -r -e class com.aimusicmaster.app.AceDownloadTest "$RUNNER" | tee "$out/download.txt"
grep -q "OK (1 test)" "$out/download.txt" || { echo "FAILED: model download"; exit 1; }
adb root > /dev/null 2>&1; sleep 2
adb shell cmd connectivity airplane-mode enable 2>/dev/null || adb shell settings put global airplane_mode_on 1
adb shell svc wifi disable; adb shell svc data disable; sleep 3
adb logcat -c || true
adb shell am instrument -w -r -e class com.aimusicmaster.app.SingerDeviceTest "$RUNNER" | tee "$out/singer.txt"
adb logcat -d | grep -E "SingerTest|SingerWorker|AceStep|AndroidRuntime|F/|lowmemorykiller|OutOfMemory" | tail -200 > "$out/logcat.txt"
tail -80 "$out/logcat.txt"
adb pull /sdcard/Android/data/$APP/files/. "$out/" > /dev/null 2>&1 || true
ls -la "$out"
grep -q "OK (1 test)" "$out/singer.txt"
