#!/usr/bin/env bash
# Offline edition on the emulator: install, airplane mode, full flow with the real model, reboot, check again.
# Run from android/ inside the emulator runner.
set -uo pipefail
[ -n "${1:-}" ] && exec > >(tee -a "$1") 2>&1
APP=com.aimusicmaster.app.offline.debug
RUNNER=$APP.test/androidx.test.runner.AndroidJUnitRunner
APK=app/build/outputs/apk/offline/debug/app-offline-debug.apk
TEST_APK=app/build/outputs/apk/androidTest/offline/debug/app-offline-debug-androidTest.apk
fail() { echo "FAILED: $*"; adb logcat -d -t 600 '*:W' | tail -n 300; exit 1; }

airplane_on() {
  adb root > /dev/null 2>&1; sleep 2
  adb shell cmd connectivity airplane-mode enable 2>/dev/null || {
    adb shell settings put global airplane_mode_on 1
    adb shell am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true > /dev/null 2>&1
  }
  adb shell svc wifi disable; adb shell svc data disable
  sleep 3
  echo "airplane_mode_on=$(adb shell settings get global airplane_mode_on)"
  adb shell ping -c 1 -W 2 1.1.1.1 > /dev/null 2>&1 && echo "warning: the emulator still has network" || echo "network: unreachable (ok)"
}

run_class() {
  local cls=$1 out=$2
  adb shell am instrument -w -r -e class "com.aimusicmaster.app.$cls" "$RUNNER" | tee "$out"
  grep -q "OK (1 test)" "$out" || fail "$cls"
}

ls -la "$APK" "$TEST_APK" || fail "APKs missing"
adb shell getprop ro.build.version.release
adb shell cat /proc/meminfo | head -2
t0=$(date +%s)
adb install -r -t "$APK" || fail "install"
echo "install took $(( $(date +%s) - t0 ))s"
adb install -r -t "$TEST_APK" || fail "install test apk"
adb shell pm grant $APP android.permission.POST_NOTIFICATIONS 2>/dev/null
adb shell dumpsys package $APP | grep -i "android.permission.INTERNET" && fail "INTERNET permission present" || echo "no INTERNET permission (ok)"
airplane_on
run_class OfflineFlowTest flow.txt

echo "---- reboot ----"
adb reboot
adb wait-for-device
for i in $(seq 1 120); do [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break; sleep 2; done
sleep 10
adb shell input keyevent 82
echo "airplane_mode_on after reboot=$(adb shell settings get global airplane_mode_on)"
airplane_on
run_class AfterRebootTest reboot.txt
echo "ALL OFFLINE TESTS PASSED"
