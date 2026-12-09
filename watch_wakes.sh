#!/bin/bash
# Log when the TV appears/disappears on the network, and its power state + wake reason.
# Usage: watch_wakes.sh [hours]   (log: ~/Documents/GitHub/tv-cleanup/wake_log.txt)
TV=192.168.1.100; L=$HOME/tv-cleanup/wake_log.txt; end=$((SECONDS + ${1:-8}*3600)); prev=""
echo "=== start $(date '+%F %T')" >> $L
while [ $SECONDS -lt $end ]; do
  if ping -c1 -W1 $TV >/dev/null 2>&1; then st=UP; else st=DOWN; fi
  if [ "$st" != "$prev" ]; then
    info=""
    if [ $st = UP ]; then
      adb connect $TV:5555 >/dev/null 2>&1
      info=$(timeout 6 adb -s $TV:5555 shell "dumpsys power | grep -E 'mWakefulness=|mLastWakeReason|mLastSleepReason' | tr -s ' ' | tr '\n' ' '; dumpsys display | grep -m1 -oE 'mScreenState=[A-Z_]+'" 2>/dev/null | tr -d '\r')
    fi
    echo "$(date '+%F %T') $st $info" >> $L; prev=$st
  elif [ $st = UP ] && [ $((SECONDS % 60)) -lt 3 ]; then
    # while up, note power state once a minute (catches dark wakes that never turn the screen on)
    w=$(timeout 5 adb -s $TV:5555 shell "dumpsys power | grep -oE 'mWakefulness=[A-Za-z]+'" 2>/dev/null | tr -d '\r')
    [ -n "$w" ] && [ "$w" != "$lastw" ] && echo "$(date '+%F %T') state $w" >> $L && lastw=$w
  fi
  sleep 2
done
echo "=== end $(date '+%F %T')" >> $L
