# Parents' TV — notes and plan

Sony BRAVIA 4K UR2 (2019 model year, MediaTek MT5893), Android TV 10, 2.3 GB RAM.
adb: `adb connect 192.168.50.82:5555` (laptop key authorized). Read the general process in ../PLAYBOOK.md,
but parents' rules apply: simple, familiar, no voice features, keep Play Store updates.

Baseline captured 2026-12-08 (read-only, nothing changed): packages_*.txt, settings_*.txt, getprop.txt, hdmi_control.txt.
These are the "current state" the revert app must restore.

## Plan (agreed with user 2026-12-08)
1. **Custom launcher / main menu**: very simple. Prototype as an HTML page first (adjust live), then build the real app.
2. **Debloat**: disable bloat, but parents use far more apps than the user. Ask before removing anything they might use.
3. **Mode toggle app**: one app that switches between "our setup" and "the way it was" (stock launcher + everything
   re-enabled), so they can go back themselves if confused. Needs to work without adb, from the TV alone.
   Note: re-enabling disabled packages needs privileges a normal app lacks, so design this before disabling anything
   (options: only hide things in our launcher instead of disabling; or keep disabled set small and revertible from the laptop).
4. **Slow wake (~1 min)** and **volume lag**, see findings below.

## Installed third-party apps (16)
Disney+, Downloader, Google Meet/Duo (tachyon), NBA, SkyShowtime, Projectivy (installed, NOT home),
Spotify, Stremio, TCL browser, Viaplay, Cast browser, DR TV, TV2 Play, SmartTube, VLC, Twitch.
Home is the stock Android TV launcher (com.google.android.tvlauncher). Netflix/YouTube/Prime are likely system apps.

## Findings
### Slow wake = it crashes and cold-boots (kernel panic), many times a day
Source: `dumpsys dropbox` (SYSTEM_BOOT entries) + persist.sys.boot.reason.history (=kernel_panic).
- 2026-12-06 22:14 boot, then nothing on Dec 7, then 21 boots from 2026-12-08 00:37 to 17:43:
  00:37, 01:54, 03:20, 03:25, 03:37, 03:42, 03:50, 04:01, 04:13, 04:19, 08:25, 08:38, 09:20, 10:00, 10:43,
  11:09, 11:45, 11:58, 12:20, 17:43. Mostly while nobody was home / asleep (standby).
- Parents turned it on/off ~05:30 with no boot then (normal wake). 17:43 boot = when they turned it on -> slow ~1 min start.
  No boot 12:20-17:43 (Play Store updated apps at 15:44 while it sat in standby).
- Pattern fits: the TV kernel-panics when resuming from standby (their power-on, or background dark wakes) and cold-boots.
  Parents also report it sometimes turning on by itself.
- Every boot has a com.android.systemui crash ~15 s in (Sony InfoBoard clock timer, "Task already scheduled or cancelled").
  That is a boot-time symptom, not the reboot cause (a systemui crash does not panic the kernel).
- fsck after unclean shutdowns only found harmless extent-tree tidy-ups, no corruption. One Bluetooth native crash 2026-12-07 19:41.
- Kernel panic details (pstore/last_kmsg) need root: not readable.
- Firmware: QTG3.200305.006.S97 build 662301 (built 2026-04-08), security patch 2026-02-01, Android TV 10.
- Next steps (need parents' OK / TV free): full power cycle (unplug from wall a few min); check System software update;
  (user plans to turn OFF Sony auto software updates, so skip the update check)
  then reduce standby wake sources one at a time and watch dropbox SYSTEM_BOOT count: CEC "auto device on"/HDMI device link
  (PS5 on HDMI 1, Powernode on HDMI 3), Remote start / network standby, Chromecast "always available".
  If panics continue: likely firmware/hardware, Sony support or factory reset (the revert-app baseline lets us restore setup).
- Memory pressure is heavy (zram 100% full, ~700 MB available), load average ~45 right after boot.

### Volume lag = HDMI-CEC round trip to a Bluesound POWERNODE 2i
- The "Bluepoint" system is a **Bluesound POWERNODE 2i** on HDMI 3 (ARC established; system audio control on, CEC volume on).
  Also on CEC: PlayStation 5 on HDMI 1.
- Sony remote volume -> TV -> CEC command -> Powernode -> status report back. Bluesound is known for slow CEC volume.
- Likely fix to test (when the TV is free): teach the Powernode the Sony remote's IR volume codes
  (BluOS app -> Player settings -> IR remote / learn), then stop the TV forwarding volume over CEC
  (hdmi_system_audio_control / "audio system volume control" off) so it isn't adjusted twice.
  Check first that the Sony remote sends volume over IR (the voice remote is BT+IR).

## Sony settings button = "Hurtige indstillinger" panel (read 2026-12-08)
Opened with KEYCODE_SETTINGS (window QuickSettingsWindowImpl, com.android.systemui). Screencap does NOT work on this TV
(returns empty), use `uiautomator dump` to read screens. Tiles, left to right, with current values:
Indstillinger (full settings) · BRAVIA-bemærkninger (notifications) · Billedindstillinger ·
Billedfunktion = **Spil** (Biograf/Spil/Grafik/Foto…) · Automatisk Billedfunktion = Til · Lys = **Max.** · Lyssensor = Til ·
Bredformatstilstand = Auto · Lydindstillinger · Lydfunktion = Musik (Biograf/Musik/Sport/Dolby Audio) ·
Højttaler = Lydsystem (TV-højttaler/Lydsystem) · Netværk = Kirkedal · Bluetooth (SONY TV VRC 001 = the remote) ·
Hjælpefunktioner · Forældrekontrol · Sluk billede (picture off) · Sleeptimer = Fra · **Aut. tænd** (auto power-on timer) ·
Alarm · Rediger (edit tiles).
- Worth checking: "Aut. tænd" and "Alarm" could explain the TV turning on by itself (separate from the kernel-panic reboots).
- Picture mode "Spil" + brightness Max for everyday TV is odd (maybe set for the PS5); ask the user.
- For our settings panel: start from the Quick Panel (~/Documents/GitHub/tv-cleanup/quickpanel), keep the Sony items parents use
  (picture mode, sound mode, speaker TV/Lydsystem, sleep timer, picture off, Wi-Fi, Bluetooth, full settings).
- TV inputs (dumpsys tv_input): Sony ExternalTvInputService HW2..HW6 + HDMI100004 (CEC device), tuner DVB terr/cable/sat.
  Quick Panel's TvInputManager "connected" + CEC-name logic should carry over.

## Sound system reconnect ("Genopret lyd") — found 2026-12-08
Parents' manual fix: Hurtige indstillinger -> Højttaler -> TV-højttaler, wait 3 s, -> Lydsystem (Bluesound Powernode on HDMI 3 ARC
stops working after they've used Bluetooth to it).
- Sony app com.sony.dtv.audiooutput (/system/app/AudioOutputService, copy + dexdump in ./apk_analysis/) has an exported,
  permission-free bound service: bind Intent(action "com.sony.dtv.audiooutput.IAudioOutputService").setPackage("com.sony.dtv.audiooutput").
  AIDL descriptor "com.sony.dtv.audiooutput.IAudioOutputService"; transaction 1 = getSpeakers():String, 2 = setSpeakers(String).
  Values: "tv_speakers" / "audio_system". setSpeakers has no caller check (only createAudioPatch tracks caller UIDs).
- Speaker value is stored in Sony settings provider content://com.sony.dtv.settingsprovider/global key "speakers";
  READ_SETTINGS is protection "normal" (an app can read it), WRITE is signature (can't write directly; use setSpeakers).
- The service itself switches speakers on SCREEN_OFF ("Change speakers:tv_speakers") and back on SCREEN_ON; possibly related.
- Auto idea: watch ARC/system-audio state (HdmiControl: mArcEstablished / mSystemAudioActivated) while speakers=audio_system,
  and run the toggle when it drops. Not tested on the TV yet (needs a small probe app installed; ask first).
- Mockup: "Genopret lyd" = 4th round button (leftmost, speaker icon) + first tile in settings panel (Lydfunktion removed per user); runs TV speakers -> 3 s -> sound system.

## Decisions 2026-12-08
- Wallpapers: Google's live background collections (landscape + underwater), photo changes every 15 min, collection re-read daily for new photos.
- Plan: disable the stock home com.google.android.tvlauncher for speed, like on the user's TCL.
  Conflict: the "Gammel menu" revert button must switch home back to it, and a normal app can't re-enable a disabled package.
  Options: (a) don't disable it, only make it non-default and restrict its background running
  (appops RUN_ANY_IN_BACKGROUND/RUN_IN_BACKGROUND ignore; it then costs almost nothing until chosen), or
  (b) disable it and make "Gammel menu" revert only from the laptop (restore script). Decide with the user.

## Weather in the real app (plan, agreed 2026-12-08)
- Open-Meteo, models=icon_seamless (DWD, parents prefer TV 2 Vejr which names DWD+NWS as sources; 2026-12-08), fallback dmi_seamless, then default; no key; free non-commercial < 10k calls/day, CC-BY attribution
  shown as "Vejrdata: Open-Meteo.com · DWD" (or · DMI when the backup was used) in the detail view.
- Fixed coordinates for Langå (Randers Kommune) 56.39026, 9.89486; no geocoding on the TV. Only coordinates are sent.
- One request: current + hourly (24 h used) + daily 7 days, wind in m/s, timezone auto (same as mockup).
- Refresh: on screen-on/launcher shown if > 30 min old, every 30 min while on, never wake-up alarms.
- Cache last response in a file; show "opdateret kl. HH.MM" if > 3 h old; hide weather (clock only) if > 12 h old/no data.

## Real launcher app "Hjem" (~/Documents/GitHub/tv-cleanup/main_hub/hjem), started 2026-12-08
- Plain javac/d8 build like Quick Panel: `./build.sh` (-> Hjem.apk), `./build.sh install` installs to 192.168.50.82.
  Package local.tv.hjem, keystore hjem.keystore (keep it: updates need the same key).
- Router (HOME filter) -> HomeActivity, or the stock home (com.google.android.tvlauncher/.MainActivity) in "Gammel menu" mode.
  "Ny menu" tile (NewMenuActivity, LEANBACK_LAUNCHER) in the old home switches back.
- Front page: ordered list, 3 columns, rows grow (12 apps = 4 rows); remove = later apps slide back; "+ Tilføj app" tile only in edit mode (hold OK on an app starts editing, Back ends it);
  hold OK = Flyt / Udskift / Fjern. SmartTube tile uses banner_smarttube.png (YouTube + SmartTube badge, same as user's TV).
- Wallpapers.java (Google collections + Bing fallback, list re-read daily, photo every 15 min), Weather.java (plan above),
  SoundFix.java (setSpeakers tv_speakers -> 3 s -> audio_system), calm mode, Quick-Panel-style settings panel.
- Emulator: AVD "parents_tv" (android-29 TV x86, 1080p). Start: `~/Android/Sdk/emulator/emulator -avd parents_tv -no-snapshot-save &`, then `TV=emulator-5554 ./build.sh install`. Hjem runs there as home (2026-12-08). Installed on the real TV 2026-12-08 (stock launcher still home until set-home-activity).
  To make it home on the TV: install, then choose it as home (Android TV has no picker: `adb shell cmd package set-home-activity local.tv.hjem/.Router`).
- 2026-12-08 (emulator session): Backspace/Esc = Back (for keyboard testing). Weather corner: hours + hint slide open/closed
  (height animation, box keeps constant width; the slide part must be match_parent or LinearLayout sizes the box from it alone).
  Forecast grows out of the corner box / shrinks back into it, menu fades; forecast bg 80% (0xCC101418) so the wallpaper shows (user's wish).
  Photo text = title on top (Google's title/place line, else from the 500px link slug), photographer name below, no "Foto af" (user's wish).
  Wallpaper cache file is now wallpapers4.json (renamed so cached lists are fetched fresh).
- Later 2026-12-08 (user): opening the forecast fades the small corner out fast (130 ms) and back in on close; "Tryk OK for mere vejr" hint removed;
  photo title + photographer always visible (not faded in calm mode); calm mode makes clock + weather 80% opaque (20% see-through).
- Clock/weather corner: thin dark outline per letter (OText, stroke 3.5px 0x8C000000 + 2.5px padding so it isn't clipped) and a dark rim
  around weather icons (WxIcon.halo, blurred alpha mask) - only text/icons, not the box (user). Checked on a white test background.

## Hjem is the home screen (2026-12-08, user's request)
- Old home disabled: `pm disable-user --user 0 com.google.android.tvlauncher` (UNDO: `adb shell pm enable com.google.android.tvlauncher`).
  Just making Hjem the HOME role holder (`cmd role add-role-holder android.app.role.HOME local.tv.hjem`, done) was NOT enough:
  Home still went to tvlauncher. Projectivy (com.spocky.projengmenu) had a HOME filter; uninstalled 2026-12-09 (user).
- While tvlauncher is disabled Hjem hides "Gammel menu" (button index 2, GONE so indices stay) and forces new mode.
- Remote's settings button -> Hjem's panel: accessibility service local.tv.hjem/.KeyService catches the remote settings button = KEYCODE_BUTTON_2 (189) on this Sony, plus KEYCODE_SETTINGS (and F12 for
  emulator tests) and opens PanelActivity (translucent, own task, over the playing app; Back/settings again closes it).
  An app update unbinds the service: `./build.sh install` now re-enables it (clear + set enabled_accessibility_services).
  adb `input keyevent` and emulator console key events do NOT reach accessibility key filters: test with the real remote
  (logcat -s HjemKeys logs every key the service sees).
- Layout fixes: weather hours 5 columns (was 6) + focus grow 1.05 (was 1.12) so the box clears the app grid (x 1405);
  TV-kanaler tile removed (parents don't use the tuner); photo text 36 px lower (bottom margin 104), moves up 44 px when the
  round buttons are selected.
- PS5 -> Home flashed (home, black, home): the TV blanks the panel ~0.1-0.5 s AFTER Hjem appears while it tears down the HDMI
  sideband video / switches picture mode. Fix: KeyService remembers the last foreground app (lastOther); if it was com.sony.dtv.tvx,
  HomeActivity.onStart keeps root at alpha 0 and fades in after HDMI_SETTLE = 900 ms. Tune HDMI_SETTLE if the flash remains / wait feels long.

## Privacy cleanup (2026-12-09, user's request) - list + undo in changed.txt / restore.sh
Disabled one at a time (pm disable-user), TV checked after each, no crashes:
Samba TV (tv.samba.ssm, on-screen content recognition), Sony interactivetvutil(+.output) (Action/Application/Voice LogCollector
services), Sony IDD agent, Sony + Google bug report senders, Google feedback, Sony promos, Sony Select, tvrecommendations,
voice: google tv.assistant, katniss (Assistant/voice search/mic button), Sony assistantadapter.
Settings: wifi_scan_always_enabled 1->0, send_action_app_error 1->0 (location_mode was already 0).
Also disabled 2026-12-09 (parents do not use them): remote start (seeds.iot.remotestart), AirPlay, HomeKit, Google Meet (tachyon). Not asked: Vewd, Apple TV app.
Kept: Cast (mediashell), tv.remote.service, Play Store, bluetooth.
Manual on the TV (Google/Sony account opt-outs, can't be set from adb): Google usage & diagnostics, ads personalisation,
Sony privacy settings (TV usage data).
- Wallpapers: TV showed only coral reefs = landscape collection fetch failed once and the day's list was underwater only.
  Wallpapers.refresh now retries 3x and logs counts (logcat -s HjemWall); cache file wallpapers5.json.
- build.sh install now presses Home afterwards if Hjem was on screen (a reinstall otherwise falls back to Sony's TV app).

## Speed (2026-12-09)
Before: MemAvailable ~500 MB of 2.3 GB, zram swap 100 MB 100% full, loadavg ~45 (MediaTek, mostly kernel threads).
Big users: tvx 148 MB, system 128, Hjem 124, dtv_svc 106, Stremio server process 106 (background!), gms 102, systemui 86,
Play Store 74+53, Spotify 57, Vewd ~65 total, uei.quicksetsdk 23.
Done: window/transition animation 1.0 -> 0.5 (animator left at default 1.0, as on the TCL), disabled b2b.rs232csupport,
demosupport, demosystemsupport, multiscreendemo, youview. Options offered: restart TV to clear processes of disabled packages,
restrict background for Stremio/Spotify, disable tuner/broadcast services (no antenna used).
- Antenna/channels off (user, 2026-12-09): hbbtvplayer, reminderservice, recapp, recservice, oadservice, broadcastservicesetup,
  broadcastclock.broadcastrequirementcontrol + clocksyncservice, tvinput.tuner. HDMI inputs (tvinput.external) unchanged,
  clock fine (auto_time=1, network). serviceinformation left alone (unclear role). PS5 via HDMI to be confirmed by the user.
- Restart 2026-12-09 05:02: MemAvailable ~575 -> ~930 MB, Hjem home + KeyService bound, only the known systemui InfoBoard boot crash.
  GOTCHA: *PERS* (persistent) system apps start at boot even when disabled-user: homekit, airplayapp, interactivetvutil ran again.
  Fixed with `pm uninstall -k --user 0` (removed for user 0, still on /system). `pm help` doesn't list it, but
  `cmd package install-existing <pkg>` works (round trip tested on multiscreendemo; it comes back ENABLED, so disable again).
  restore.sh now does install-existing + pm enable. Persistent processes ignore am force-stop: gone only after the next boot (verify).
  airplayptp = native root daemon from init, can't stop without root (~2.6 MB, left).
- Restart 2026-12-09 05:11: homekit/airplayapp/interactivetvutil no longer start (uninstall --user 0 works), MemAvailable ~900 MB.
- Boot crash = Sony bug in com.android.systemui: InfoBoard.onConfigurationChanged -> onStart -> startUpdateClockTimer schedules
  the same TimerTask twice (IllegalStateException). No setting for InfoBoard; systemui is protected -> not fixable without root/
  firmware. Harmless (once, ~15 s after boot, systemui restarts). "/vendor/bin/cat CANNOT LINK libtombstone" in crash log = broken
  Sony diag tool from init, harmless.
- OLED burn-in: screensaver (com.google.android.backdrop) after screen_off_timeout 5 min idle, dreams enabled; Hjem doesn't keep
  the screen on. Static Hjem parts (clock/weather, buttons, photo text) only show <=5 min while idle.
- Calm mode v2 (user, 2026-12-09): starts after 30 s without a key, ANY selection (was: only weather focused, 8 s); grid/inputs/
  buttons fade to 0, clock+weather to 80 %, shade .45 -> .62 (slight dim; before it went to .25 = brighter), all linear over 5 min.
  First key is swallowed only if calm started >15 s ago. Screensaver still starts at 5 min idle (screen_off_timeout).
- INCIDENT 2026-12-09 05:16: build.sh ignored javac errors and installed an APK without classes -> Hjem crash-looped
  (ClassNotFound Router), TV showed the home chooser. Also build.sh's `set -e` + `grep -c` (0 matches) silently stopped before
  install when Hjem wasn't on screen. Both fixed: javac failure aborts the build; grep -c has `|| true`.
  Recovery: fixed install, `cmd role add-role-holder android.app.role.HOME local.tv.hjem`, Home.
- Hjem screensaver HjemDream (2026-12-09, LIVE on TV, screensaver_components switched): same photos, shade = HomeActivity.CALM_SHADE (.52, calm mode
  now ends there: very slight dim, seamless handover), new photo every 2 min with slow pan/zoom. Clock + current weather +
  title/name bottom right, right-aligned, 70 % opaque, creeping 1 px per 8 s within 50x36 px (never noticeably moving).
  Enable: settings put secure screensaver_components local.tv.hjem/local.tv.hjem.HjemDream (undo: com.google.android.backdrop/.Backdrop)
- Menu photo now stays 5 h (remembered across restarts: prefs bgTime/bgUrl). Previous/next photo buttons bottom left
  (small until focused, like the util buttons); Tilslutninger moved up to make room.
- 2026-12-09 later: calm mode no longer dims (shade constant .45 = screensaver); clock/weather AND photo text fade to
  HjemDream.INFO_ALPHA (.5), screensaver text .5 too. Calm state survives onPause (no flash at screensaver handover);
  onResume ends calm + resets lastKey. Projectivy uninstalled (it caused the boot-time home chooser). Weather expand
  measured 60 fps / no drops on TV; first runs after boot/update stutter (JIT/shaders). User wants original 300 ms speed.
  Test trick: build with IDLE_CALM 3 s / CALM_FADE 10 s + screen_off_timeout 15000 (emulator) to see the handover.
- AUDIO / VOLUME (2026-12-09): sound goes TV -> HDMI ARC -> Bluesound POWERNODE 2i (192.168.50.249, BluOS API :11000,
  no auth, ~10 ms). With ARC the TV forwards volume over CEC; POWERNODE took 1 step/s (fw before 4.18.26), after update
  quick double presses still merge (TV sends Pressed,Pressed without Release). Volume keys never reach accessibility on
  this TV (handled before the filter) -> can't intercept. No CEC-volume switch in BluOS app nor Sony (only all of BRAVIA
  Sync, which ARC needs). Minijack test (TV headphone out -> POWERNODE Analog In 2): TV volume instant, 1 step/press,
  TV headphone curve = Android default (1:-58, 20:-40, 60:-17, 100:0 dB); POWERNODE curve ~ 45*log10(v/100) dB.
  Bluetooth to POWERNODE uses its single shared volume (phone may change it). Parents DO use Bluetooth.
  Built: BluOS.java (client + /24 scan, host cached in prefs bluosHost) + AudioRoute.java: priority optical > HDMI ARC >
  minijack; without ARC, KeyService copies TV volume (0-100) to POWERNODE over Wi-Fi (coalesced) and pulls it back from
  Bluetooth; "Genopret lyd" = BluOS switch to TV input (+ old Sony speaker dance in HDMI mode / if no answer).
  Panel tile "Wi-Fi-lydstyrke: til/fra" (prefs wifiVolume, default on). Plan: optical cable Toslink -> mini-Toslink
  (TV DIGITAL AUDIO OUT -> POWERNODE OPTICAL IN 2), HDMI out of POWERNODE. Still to test: does Sony keep optical fixed?
  Test-only state left: none (POWERNODE back on HDMI ARC at 14). KeyService DISABLED on user request (old Sony quick
  menu temporarily) -> re-enable: settings put secure enabled_accessibility_services local.tv.hjem/local.tv.hjem.KeyService
- Hold-to-repeat volume (2026-12-09): remote "SONY TV VRC 001" (BT, /dev/input/event3) sends KEY_VOLUMEDOWN DOWN at press
  and UP at release (getevent), but Android turns it into ONE step: logcat only "WindowManager: volumeTarget=..." on DOWN,
  no UP trace, no key repeats, never reaches accessibility -> can't build hold-to-repeat (unlike the TCL, which logs both).
  Option for optical mode only: acceleration on quick consecutive presses (not built; asked user).
- Start-at-2 (built, live): AudioRoute.watchSource long-polls /Status?timeout=60&etag=; on switch to Bluetooth or
  Spotify Connect -> volume 2. HDMI mode: TV volume during BT/Spotify goes over CEC (works, slow, drops presses).
- Manifest now usesCleartextTraffic=true (needed for http://POWERNODE:11000; was false -> scan found nothing).
- HOLD-TO-REPEAT VOLUME WORKS (2026-12-09): "dumpsys input" -> "KeyDowns: 1 keys currently down" while a key is held
  (remote SONY TV VRC 001). VolumeHold.java: on a volume change, a poll thread reads the input dump (IBinder.dumpAsync of
  ServiceManager "input", needs DUMP: `pm grant local.tv.hjem android.permission.DUMP`, build.sh does it) every 100 ms
  (a read takes 40-100 ms); a separate step thread fires adjustStreamVolume(FLAG_SHOW_UI) exactly on the curve
  2/s + 0.5/s per s after 0.5 s (user's pick; 4 s hold ~ 10 steps). Step only if last "held" reading < 250 ms old.
  Two threads = smooth (single-thread version stepped on the poll grid and felt laggy). Works in every mode; with HDMI the
  steps still go over CEC. Gated by the Wi-Fi-lydstyrke tile.
- Hold also: Bluetooth/Spotify start at volume 2; without HDMI the TV remote moves the POWERNODE by steps over Wi-Fi.
- 2026-12-09 later:
  - Photo categories: button left of prev/next, 10 categories (8 Google + Earth View bundled list in res/raw + Bing collected up to 365).
    Fair mix (each category capped 150, dealt in turn). Per-category "changed" dates tracked in wallpapers9.json.
  - FPS: calm fade stepped at 2 fps; screensaver photo is STILL (no pan), crossfades/fades stepped at 30 fps, drift 1 px/min on the
    clock tick. Measured: still screensaver 0-1 frames/min (Google Backdrop ~0.1 fps).
  - PS5 off -> back to menu: rest mode keeps HDMI "connected", so KeyService (canRetrieveWindowContent) checks Sony's TV app once a
    second for "Intet signal"/no_signal_wallpaper view; picture seen 5 s, then no signal 5 s -> HOME + toast. Tested OK 10:59.
    TV input state follows the PS5's CEC power report, which lags 1-2 min; menu redraws inputs live (TvInputCallback).
  - TV already broadcasts CEC <Standby> 0F:36 on sleep; PS5 needs System > HDMI > Device Link + Link Power-Off.
  - build.sh restores the screensaver if an update killed it (otherwise the TV went to sleep).

## Wi-Fi volume over HDMI ARC + own volume bar (Dec 9)
- Quick panel tile "Wi-Fi-lydstyrke": on = TV's CEC volume off (`hdmi_control_volume_control_enabled=0`), ARC sound stays,
  Hjem mirrors the TV's ARC volume number to the POWERNODE over Wi-Fi (instant, every press counts). Falls back to CEC
  volume if the POWERNODE stops answering; switches back automatically when it answers again. restore.sh sets it back to 1.
- Sony draws no volume bar without CEC volume, so Hjem draws a copy (VolumeBar.java, accessibility overlay):
  speaker + number + "Lydsystem" bottom left, thin track, dark mist from the bottom edge fading up and to the right (no black strip),
  near-instant fade in, glides down on exit, hides 2.5 s after the last change.
