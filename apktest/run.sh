mkdir -p out; P=com.birgsol.ai
adb install -g app.apk
adb shell dumpsys package com.google.android.webview | grep -m1 versionName > out/webview.txt
adb shell dumpsys package com.birgsol.ai | grep versionName > out/app.txt; adb logcat -c
adb shell am start -W -n $P/.MainActivity
for t in 6 8 15; do sleep $t; adb exec-out screencap -p > out/fresh_$t.png; done
# Android kills it in the background and restores it
adb shell input keyevent KEYCODE_HOME; sleep 3; adb shell am kill $P; sleep 2
adb shell am start -W -n $P/.MainActivity; for t in 5 7 8; do sleep $t; adb exec-out screencap -p > out/restored_$t.png; done; adb shell pidof $P > out/pid.txt
adb logcat -d | grep -iE "chromium|cr_|AndroidRuntime|birgsol|webview|lowmemory|ActivityManager|ActivityTaskManager|DEBUG" | tail -600 > out/log.txt
true
