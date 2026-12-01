#!/usr/bin/env bash
set -eu
apk=native-app/android/app/build/outputs/apk
adb install "$apk/debug/app-debug.apk"
adb install "$apk/androidTest/debug/app-debug-androidTest.apk"
adb shell svc wifi disable
adb shell svc data disable
adb shell settings put system show_touches 1
adb shell screenrecord --size 540x960 --time-limit 30 /sdcard/shell.mp4 &
recorder=$!
adb shell am instrument -w xyz.haoduoyu.personal.shellpreview.test/androidx.test.runner.AndroidJUnitRunner | tee "$RUNNER_TEMP/gesture-results"
adb shell pkill -INT screenrecord || true
wait "$recorder" || true
adb pull /sdcard/shell.mp4 shell-gestures.mp4
grep -F 'OK (1 test)' "$RUNNER_TEMP/gesture-results"
