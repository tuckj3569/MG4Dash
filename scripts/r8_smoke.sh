#!/bin/sh
# Smoke test of the shrunk (R8) build: installs the emulator release APK, opens each page and
# fails on any crash. Run in an Android 9 emulator (CI: .github/workflows/r8-smoke.yml).
set -u
PKG=app.mg4dash.emu
APK=${1:-app/build/outputs/apk/emulator/release/app-emulator-release.apk}
adb root >/dev/null 2>&1; sleep 3; adb wait-for-device
# root: the pages are not exported, only root can open them directly
# -g: runtime permissions granted, as the car grants them to the system app
adb install -r -g "$APK" || exit 1
adb logcat -c
fail=0
for a in .MainActivity .pages.ClimateActivity .pages.VehicleActivity .pages.TripsActivity .pages.SoundActivity \
         .pages.PhoneActivity .pages.EnergyActivity .settings.SettingsActivity .apps.AppsActivity; do
  out=$(adb shell am start -W -n "$PKG/app.mg4dash$a" 2>&1)
  case "$out" in *"Permission Denial"*|*"not exported"*|*Error*) echo "FAIL $a: not opened: $out"; fail=1; continue;; esac
  sleep 6
  if ! adb shell pidof "$PKG" >/dev/null; then echo "FAIL $a: process gone"; fail=1; fi
  echo "ok $a"
done
# Each gauge on the Vehicle page and on the 7" cluster, a second display here, with each small graph and the drive's peak: drawn by
# code no other page opens
adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow
adb shell settings put global overlay_display_devices 800x480/160; sleep 3
prefs=$(adb shell find /data -name mg4launcher.xml 2>/dev/null | tr -d '\r' | grep "$PKG" | head -1)
[ -n "$prefs" ] || { echo "FAIL gauges: settings not found"; fail=1; }
ids="arc waves live orb drift consumption history battery"
[ -z "$prefs" ] || for strip in 0 1 2 3; do for g in $ids; do
  look=$(for i in $ids; do printf '%s.strip=%s;%s.peak=1;' "$i" "$strip" "$i"; done)
  adb pull "$prefs" /tmp/gauges.xml >/dev/null 2>&1
  sed -i -E '/name="(home_style|gauge_set|gauge_look|gauge_other_on|gauge_other_now|gauge_on_tyres|cluster_nav_takeover|cluster_now|tutorial_shortcuts_seen)"/d; s#</map>##' /tmp/gauges.xml
  cat >> /tmp/gauges.xml <<EOF
<int name="home_style" value="1" /><boolean name="tutorial_shortcuts_seen" value="true" />
<string name="gauge_set">$(echo $ids | tr ' ' ',')</string><string name="gauge_look">$look</string>
<boolean name="gauge_other_on" value="true" /><string name="gauge_other_now">$g</string><boolean name="gauge_on_tyres" value="false" />
<boolean name="cluster_nav_takeover" value="true" /><string name="cluster_now">$g</string>
</map>
EOF
  adb push /tmp/gauges.xml /data/local/tmp/gauges.xml >/dev/null 2>&1
  # In one go: it is a home screen, started again by Android as soon as it is stopped, and must find these settings, not the last ones
  adb shell "am force-stop $PKG; cat /data/local/tmp/gauges.xml > $prefs"
  adb shell am start -W -n "$PKG/app.mg4dash.pages.VehicleActivity" >/dev/null 2>&1; sleep 4
  adb shell dumpsys window windows | grep -q "MG4Dash cluster" || { sleep 6; adb shell dumpsys window windows | grep -q "MG4Dash cluster"; } ||
    { echo "FAIL gauge $g, graph $strip: not on the cluster"; fail=1; }
  case $g in live|orb|consumption|history|battery) kind=$(echo "$g" | tr a-z A-Z);; *) kind=DRIFT_POWER;; esac
  on=$(adb logcat -d | grep -o "gauge=[A-Za-z_]*" | tail -1)
  [ "$on" = "gauge=$kind" ] || { echo "FAIL gauge $g, graph $strip: the cluster has $on"; fail=1; }
  if ! adb shell pidof "$PKG" >/dev/null; then echo "FAIL gauge $g, graph $strip: process gone"; fail=1; else echo "ok gauge $g, graph $strip"; fi
  adb pull "$prefs" /tmp/gauges.xml >/dev/null 2>&1
  grep -q "gauge_other_now\">$g<" /tmp/gauges.xml || { echo "FAIL gauge $g: not the one chosen"; fail=1; }
done; done
sleep 5
if adb logcat -d -b crash -b main | grep -E "FATAL EXCEPTION|AndroidRuntime: (Process|java\.|kotlin\.)" | grep -B2 -A30 "$PKG\|app\.mg4dash"; then
  echo "FAIL: crash in the shrunk build"; fail=1
fi
adb shell settings delete global overlay_display_devices >/dev/null
[ $fail = 0 ] && echo "R8 smoke test passed"
exit $fail
