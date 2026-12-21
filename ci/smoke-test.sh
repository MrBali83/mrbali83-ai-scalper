#!/bin/bash
# Installs the debug APK on the emulator, walks through every screen, starts the bot in Paper mode,
# triggers EMERGENCY STOP and fails if the app crashes. Screenshots + logcat go to smoke/.
APK="$1"
PKG=eu.mrbali83.aiscalper.debug
OUT=smoke
mkdir -p "$OUT"
fail=0

ui_dump() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml "$OUT/ui.xml" >/dev/null 2>&1
}

tap_text() {
  ui_dump
  local xy
  xy=$(python3 ci/find_node.py "$1" "$OUT/ui.xml")
  if [ -n "$xy" ]; then adb shell input tap $xy; echo "tapped '$1' at $xy"; else echo "WARN: '$1' not found on screen"; fi
}

shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
alive() { adb shell pidof "$PKG" >/dev/null || { echo "APP NOT RUNNING after: $1"; fail=1; }; }

adb install -r -g "$APK" || exit 1
adb logcat -c
adb shell am start -W -n "$PKG/eu.mrbali83.aiscalper.ui.MainActivity"
sleep 15; shot 01_launch; alive launch
tap_text "I understand"; sleep 25
shot 02_dashboard; alive dashboard
tap_text "Control"; sleep 3; shot 03_control; alive control
tap_text "START BOT"; sleep 25; shot 04_bot_started; alive start
adb shell dumpsys activity services "$PKG" > "$OUT/service_running.txt"
tap_text "Dashboard"; sleep 5; shot 05_dashboard_running; alive dashboard2
adb shell input swipe 500 1600 500 400 300; sleep 2; shot 06_dashboard_scrolled
tap_text "Trades"; sleep 3; tap_text "EVENT LOG"; sleep 2; shot 07_event_log; alive events
tap_text "Backtest"; sleep 3; shot 08_backtest; alive backtest
tap_text "Settings"; sleep 3; shot 09_settings; alive settings
tap_text "Control"; sleep 3; tap_text "EMERGENCY STOP"; sleep 2; tap_text "STOP EVERYTHING"; sleep 6
shot 10_emergency_stop; alive emergency
adb logcat -d > "$OUT/logcat.txt"
adb logcat -d -b crash > "$OUT/crash.txt" 2>/dev/null
if grep -q "FATAL EXCEPTION" "$OUT/logcat.txt"; then
  echo "CRASH DETECTED"; grep -A 40 "FATAL EXCEPTION" "$OUT/logcat.txt" | head -80; fail=1
fi
grep -iE "okx|Scalper|AndroidRuntime" "$OUT/logcat.txt" | tail -40
echo "smoke result: fail=$fail"
exit $fail
