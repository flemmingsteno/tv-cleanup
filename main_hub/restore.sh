#!/bin/bash
# Re-enable everything in changed.txt and put changed settings back (parents' Sony).
TV=${TV:-192.168.50.82:5555}
adb connect $TV >/dev/null
grep -v '^#' "$(dirname "$0")/changed.txt" | awk '{print $1}' | grep . | while read p; do
  echo "restore $p"; adb -s $TV shell cmd package install-existing "$p" >/dev/null; adb -s $TV shell pm enable "$p"
done
# settings changed for privacy (original values)
adb -s $TV shell settings put global wifi_scan_always_enabled 1
adb -s $TV shell settings put secure send_action_app_error 1
adb -s $TV shell settings put global window_animation_scale 1.0
adb -s $TV shell settings put global transition_animation_scale 1.0
adb -s ${TV:-192.168.50.82:5555} shell settings put secure screensaver_components com.google.android.backdrop/.Backdrop
adb -s ${TV:-192.168.50.82:5555} shell settings put system dim_screen 1
adb -s $TV shell settings put global hdmi_control_volume_control_enabled 1   # Hjem Wi-Fi volume switches TV CEC volume off
