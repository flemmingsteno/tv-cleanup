#!/bin/bash
# Re-enable everything disabled during the TV cleanup. Usage: bash restore.sh [TV_IP]
TV=${1:-192.168.1.100}:5555
adb connect $TV
while read -r p; do [ -n "$p" ] && echo "enable $p" && adb -s $TV shell pm enable "$p"; done < "$(dirname "$0")/changed.txt"
