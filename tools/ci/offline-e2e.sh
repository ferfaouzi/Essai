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

# The emulator images have no text-to-speech voice. Install eSpeak NG (open source, offline, Arabic + French)
# from F-Droid so the "phone voice reads the lyrics" path runs against a real engine. Best effort: if it cannot
# be installed, the test still checks that a song without a voice is reported as such.
install_tts() {
  local pkg=com.reecedunn.espeak vc
  vc=$(curl -fsSL --retry 3 "https://f-droid.org/api/v1/packages/$pkg" | python3 -c 'import sys,json; print(json.load(sys.stdin)["suggestedVersionCode"])') \
    || { echo "tts: F-Droid index unreachable"; return 0; }
  curl -fsSL --retry 3 -o "${RUNNER_TEMP:-/tmp}/espeak.apk" "https://f-droid.org/repo/${pkg}_${vc}.apk" || { echo "tts: download failed"; return 0; }
  adb install -r "${RUNNER_TEMP:-/tmp}/espeak.apk" || { echo "tts: install failed"; return 0; }
  adb shell settings put secure tts_default_synth $pkg
  # first start unpacks the voice data shipped in the APK
  timeout 60 adb shell am start -W -a android.speech.tts.engine.INSTALL_TTS_DATA -p $pkg > /dev/null 2>&1
  sleep 10
  timeout 60 adb shell am start -W -a android.speech.tts.engine.CHECK_TTS_DATA -p $pkg > /dev/null 2>&1
  sleep 5
  timeout 20 adb shell input keyevent 4
  adb shell am force-stop $pkg
  echo "tts: eSpeak NG (versionCode $vc) installed, default engine=$(adb shell settings get secure tts_default_synth)"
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
install_tts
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

# ACE-Step singing engine (one API level): network on for the one-time download from Settings, then airplane
# mode again for the sung song and the instrumental.
if [ "${ACE_TEST:-}" = 1 ]; then
  echo "---- ACE-Step ----"
  adb shell cmd connectivity airplane-mode disable 2>/dev/null || {
    adb shell settings put global airplane_mode_on 0
    adb shell am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false > /dev/null 2>&1
  }
  adb shell svc wifi enable; adb shell svc data enable; sleep 10
  adb shell df -h /data | tail -1
  run_class AceDownloadTest ace-download.txt
  adb shell run-as $APP ls -la files/acestep
  airplane_on
  adb shell cat /proc/meminfo | head -2
  adb shell am instrument -w -r -e class "com.aimusicmaster.app.AceSongTest" "$RUNNER" | tee ace.txt
  for s in $(adb shell run-as $APP ls files/studio/audio | tr -d '\r' | grep '\.mp3$'); do
    adb exec-out run-as $APP cat "files/studio/audio/$s" > "../ace-emulator-$s"
  done
  ls -la ../ace-emulator-* 2>/dev/null
  grep -q "OK (1 test)" ace.txt || fail "AceSongTest"
fi
echo "ALL OFFLINE TESTS PASSED"
