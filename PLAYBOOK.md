# Google TV / Android TV debloat playbook

Written from the TCL Smart TV Pro (G10, Android TV 12, 1.8 GB RAM) cleanup on 2026-11-26.
Reuse for the next TV. Steps marked **[TCL]** are TCL/Realtek specific; check the package names on a new brand.

## 0. Before touching anything
1. On the TV: Settings → System → About → press Build 7× → Developer options → **USB debugging ON** (and network debugging if offered).
2. Find the TV IP, then `adb connect <IP>:5555` and accept the prompt on the TV ("always allow").
3. Make a new folder per TV (e.g. `~/Documents/GitHub/tv-cleanup-<name>/`), copy `restore.sh`, start an empty `changed.txt`.
4. Save original settings first (`original_settings.txt`):
   `settings get global window_animation_scale` / `transition_animation_scale` / `animator_duration_scale`,
   `settings get secure screensaver_components`, `enabled_accessibility_services`, `location_mode`.
5. Snapshot: `pm list packages -e > enabled_before.txt`, `pm list packages -3 -i > user_apps.txt`, `dumpsys meminfo > meminfo_before.txt`.

## 1. Disable bloat (reversible)
- Always `pm disable-user --user 0 <pkg>` (never `pm uninstall` for system apps) and append the package to `changed.txt`. `restore.sh` re-enables everything.
- **One risky package at a time**, then verify (screenshot: `adb shell screencap -p /sdcard/s.png && adb pull /sdcard/s.png`).
- Disabled on the TCL (safe there): see `changed.txt`. Categories:
  - TCL extras **[TCL]**: ttvs, messagebox, interactive, logkit, smartalexa, waterfall.overseas, channelplus, esticker, exhibit, ocean.instructions, repairguide, usercenter, airplay2, miracast, magiconnectfree, gamebar, hearaid, ui_mediaCenter, browser, t_solo, guard, tv.tclhome_passive, dashboard, suspension; realtek.airplay2; tv.samba.ssm.ui
  - Google: katniss (Assistant), play.games, feedback, talkback, videos, youtube.tv (replaced by SmartTube), syncadapters.calendar
  - Android: printspooler, providers.calendar, dynsystem, wallpaper.livepicker
  - Preloaded: netflix.tokenmanager, amazonvideo.livingroom
- **Keep**: com.google.android.gms, gsf, apps.mediashell (Cast), tv.remote.service (phone remote), bluetooth, tcl.tv + tcl.tvinput (HDMI/inputs) **[TCL]**, tcl.systemserver, dreamx (user wanted the Google screensaver), keyboard, webview.
- Disabling `com.tcl.suspension` removes TCL's input bar → Quick Panel replaces it.

## 2. Replace the launcher (Projectivy)
1. Install Projectivy Launcher (com.spocky.projengmenu) from Play Store, set as home, enable its accessibility service.
2. Disable `com.google.android.apps.tv.launcherx` **and then** `com.google.android.tungsten.setupwraith`.
   - Disabling launcherx alone makes setupwraith's RecoveryActivity the home screen.
   - Disabling setupwraith caused a reboot/network drop once — expect it, reconnect adb.
3. Projectivy custom tile images are Premium-only (user declined) → use banner shortcut APKs (step 5).

## 3. Speed / RAM tweaks
- Animations: `settings put global window_animation_scale 0.5` and `transition_animation_scale 0.5`, but keep `animator_duration_scale 1.0` — at 0.5 Projectivy's focus glow pulses twice as fast and looks like aggressive blinking.
- Projectivy tile pulse: Settings → Projectivy Launcher settings → Appearance → Cards → turn off "focused card animation" (static outline).
- When rebinding a11y services, write the full value explicitly (don't capture it into a shell var via `adb shell` — got clobbered once).
- Uninstall duplicate **user** apps the person doesn't use (back up first:
  `adb pull $(pm path <pkg>)` for every split into `apk_backup/`; reinstall with `adb install-multiple`).
- Spotify etc. idling: `cmd appops set <pkg> RUN_ANY_IN_BACKGROUND ignore` if wanted.
- **Play Store**: keep it enabled (a disabled store can't be opened from the TV), but
  `cmd appops set com.android.vending RUN_ANY_IN_BACKGROUND ignore` and `RUN_IN_BACKGROUND ignore`, then force-stop.
  User turns off Settings → Auto-update apps and updates manually. Saved ~250 MB peaks. Undo with `allow`.
- Don't bother: "background process limit" dev option (resets on reboot), restricting gms/bluetooth.
- Expect cached memory to look high; judge by `MemAvailable` in /proc/meminfo (went 755 → 800 MB).

## 4. Quick Panel app (`quickpanel/`)
Custom accessibility-service app, package `local.tv.quickpanel`. Build: `./build.sh install` (no Gradle; SDK at `~/Android/Sdk`, build-tools 34; set `TV=<ip>:5555`).
- Remote settings button = `KEYCODE_NOTIFICATION` → toggles the panel (replaces launcherx's panel).
- Remote input button = `KEYCODE_TV_INPUT` → own input bar.
- HDMI auto-switch (KeyService): TV on + PC awake → PC input; PC turns on → PC input **only if on the home screen**; PC turns off → home **only if watching the PC input**.
- **Adapt per TV**: `PC_INPUT` in KeyService.java (find IDs with `dumpsys tv_input` — TCL HDMI1 was `com.tcl.tvinput/.TvPassThroughService/HW15`), and the "watching HDMI" package (`com.tcl.tv` on TCL).
- After every reinstall the a11y service is unbound: set `enabled_accessibility_services` to Projectivy only, then back to `<projectivy>:local.tv.quickpanel/local.tv.quickpanel.KeyService`.
- Testing: `adb shell input keyevent` does NOT reach accessibility key filters — use the real remote. `logcat -s QuickPanel` shows decisions.
- Projectivy 4.68 has no button remapping, hence Quick Panel's own key service.

## 5. Banner shortcuts (`shortcuts/build.sh`)
`./build.sh <suffix> "<Label>" <target.pkg> <banner.png> install` → `local.tv.shortcut.<suffix>` that opens the real app with a custom banner.
Then Projectivy → Edit categories → <row> → Manage apps.
Projectivy caches banners: `am force-stop com.spocky.projengmenu; pm trim-caches 999G`, then rebind its a11y service (see step 4).

## 6. TCL gotchas **[TCL]**
- TCL blocks background start via custom appop `APP_AUTO_START`: run `appops set <pkg> APP_AUTO_START allow` for Projectivy and Quick Panel, or their a11y services won't bind after boot.
- TCL Picture/Sound screens must be opened with explicit actions (`android.settings.DISPLAY_SETTINGS`, `com.android.tv.action.VIEW_SOUND_SETTINGS`) or they close instantly.
- `/usr/bin/sdkmanager` on this PC is NVIDIA's; Android's is `~/Android/Sdk/cmdline-tools/latest/bin/sdkmanager`.

## 7. Verify at the end
- Reboot the TV; check Projectivy is home, `dumpsys accessibility | grep label=` lists both services, the remote buttons work, Cast works, HDMI auto-switch works.
- Open issue from the TCL: rare PC-screen stutter (~every 2 h) while the TV sleeps; `watch_wakes.sh [hours]` logs wakes to `wake_log.txt` (only runs while this laptop is awake).

## Next TV: parents' TV
This playbook reflects the user's own TV and preferences. The parents' TV will have more apps and needs a different config:
ask which apps they use and how (voice search, live TV, a set-top box on HDMI?) before disabling anything; prefer keeping things familiar
(stock launcher may beat Projectivy, keep Play Store auto-updates). Parents do NOT want voice features (they fear them): disable Assistant (katniss), voice search and mic permissions, and make the remote mic button do nothing) and skip PC-specific features like HDMI auto-switch unless wanted.

## Expectations (learned on the TCL)
Free RAM barely moved: ~800 MB idle before, ~870–880 MB after (of 1.8 GB). Android fills spare RAM with cached apps anyway, and Projectivy (~160 MB) uses more than the stock launcher it replaced (~133 MB). The real wins are fewer background wake-ups/ads/telemetry, faster-feeling animations and a cleaner home screen — tell the user that up front instead of promising more RAM.
- HDMI blips on a connected PC while the TV sleeps: check `logcat | grep getWakeUpReason` and `dumpsys alarm` — on the TCL it was firmware RTC dark wakes (~10 min after sleep) re-initialising HDMI; NOT fixable on the TV (static IP / network standby off didn't help). Fix on the PC side (disconnect TV display while off) or EDID emulator.
- Static IPs: NEVER pick one inside the router's DHCP pool (TP-Link pool starts at .100 — a static .100 on the TV collided with the PC). Use a router DHCP reservation instead, or an address below the pool (e.g. .50).
