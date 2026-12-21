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

SIZE=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1)
W=${SIZE%x*}; H=${SIZE#*x}
echo "screen ${W}x${H}"

# tap_text TEXT [scroll]: finds a node by exact text/content-desc; optionally scrolls down to find it
tap_text() {
  local tries=1 xy=""
  [ "$2" = "scroll" ] && tries=6
  for i in $(seq 1 $tries); do
    ui_dump
    xy=$(python3 ci/find_node.py "$1" "$OUT/ui.xml")
    [ -n "$xy" ] && break
    adb shell input swipe $((W/2)) $((H*7/10)) $((W/2)) $((H*3/10)) 400; sleep 1
  done
  if [ -n "$xy" ]; then adb shell input tap $xy; echo "tapped '$1' at $xy"; return 0; fi
  echo "WARN: '$1' not found on screen"; return 1
}

dump_events() {
  for f in mrbali83_scalper.db mrbali83_scalper.db-wal mrbali83_scalper.db-shm; do
    adb exec-out run-as "$PKG" cat "databases/$f" > "$OUT/$f" 2>/dev/null
  done
  python3 - "$OUT/mrbali83_scalper.db" <<'PY' > "$OUT/events.txt"
import sqlite3, sys, datetime
c = sqlite3.connect(sys.argv[1])
for ts, cat, lvl, msg in c.execute("SELECT ts, category, level, message FROM events ORDER BY ts"):
    print(datetime.datetime.utcfromtimestamp(ts / 1000).strftime("%H:%M:%S"), lvl, cat, msg)
for row in c.execute("SELECT instId, buyScore, sellScore, regime, decision FROM signals ORDER BY ts DESC LIMIT 10"):
    print("SIGNAL", row)
PY
  echo "---- app event log ----"; cat "$OUT/events.txt"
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
tap_text "START BOT" scroll; sleep 25; shot 04_bot_started; alive start
adb shell dumpsys activity services "$PKG" > "$OUT/service_running.txt"
tap_text "Dashboard"; sleep 5; shot 05_dashboard_running; alive dashboard2
adb shell input swipe $((W/2)) $((H*7/10)) $((W/2)) $((H*2/10)) 400; sleep 2; shot 06_dashboard_scrolled
tap_text "Trades"; sleep 3; tap_text "EVENT LOG"; sleep 2; shot 07_event_log; alive events
tap_text "Backtest"; sleep 3; shot 08_backtest; alive backtest
tap_text "Settings"; sleep 3; shot 09_settings; alive settings
tap_text "Control"; sleep 3; tap_text "EMERGENCY STOP" scroll; sleep 2; tap_text "STOP EVERYTHING"; sleep 6
shot 10_emergency_stop; alive emergency
dump_events
adb logcat -d > "$OUT/logcat.txt"
adb logcat -d -b crash > "$OUT/crash.txt" 2>/dev/null
if grep -q "FATAL EXCEPTION" "$OUT/logcat.txt"; then
  echo "CRASH DETECTED"; grep -A 40 "FATAL EXCEPTION" "$OUT/logcat.txt" | head -80; fail=1
fi
grep -i "TradingService" "$OUT/service_running.txt" | head -3
echo "smoke result: fail=$fail"
exit $fail
