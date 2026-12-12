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
- Quick panel tile "Wi-Fi lydkontrol": on = TV's CEC volume off (`hdmi_control_volume_control_enabled=0`), ARC sound stays,
  Hjem mirrors the TV's ARC volume number to the POWERNODE over Wi-Fi (instant, every press counts). Falls back to CEC
  volume if the POWERNODE stops answering; switches back automatically when it answers again. restore.sh sets it back to 1.
- Sony draws no volume bar without CEC volume, so Hjem draws a copy (VolumeBar.java, accessibility overlay):
  speaker + number + "Lydsystem" bottom left, thin track, dark mist from the bottom edge fading up and to the right (no black strip),
  near-instant fade in, glides down on exit, hides 2.5 s after the last change.

## Weather panel (Dec 9)
- 24 h curve + glow: orange at +1° and above, icy blue (0xFF5AB8FF) at -1° and below, blended across zero;
  the cold part of the glow is drawn stronger (blue shows less on the dark background).
- 7-day bars: each is a timeline of its day (midnight to midnight), coloured hour by hour,
  scaled to the week (coldest hour = blue, warmest = orange). Replaced the old low..high range bar, which read like a timeline.
- "Regnrisiko" label moved one line up (left edge) so a 100% rain label fits under it.
- Quick panel: Hjælpefunktioner tile removed; "Alle indstillinger" is now a small cogwheel top right in the panel header
  that shows its label when focused. Bluetooth tile opens "Fjernbetjeninger og tilbehør": SLICE_SETTINGS + slice_uri content://com.google.android.tv.btservices.settings.sliceprovider/general (pairing screen as fallback).
- Tested Dec 9: Wi-Fi volume quick presses, holding, phone sources (bar shows the phone's real level only), and the
  fallback: POWERNODE unreachable -> warning + HDMI-CEC volume on (our bar hides); answering again -> back to Wi-Fi
  volume by itself within ~1 min.
- TV turning on (remote or PS5): if the POWERNODE is actually playing something else (state stream/play: phone over
  Bluetooth/Spotify, radio), it keeps the speakers. Paused/stopped: the POWERNODE switches to the TV as before.
  The TV itself grabs the POWERNODE over HDMI-CEC as it wakes (<System Audio Mode Request> 05:70, POWERNODE switches
  ~4 s later), so Hjem hands it back: within 30 s of SCREEN_ON, a switch to the TV input while music was playing is
  undone with /Play?url=Spotify:play or Capture:bluez:bluetooth.
- Dropped "phone starts at volume 2" and its jump guard (Dec 9, user): a phone taking over keeps its own level,
  so the phone's remembered volume no longer blips loud on the first press.
- Remote media keys (play 126, pause 85, next 90 = FAST_FORWARD, prev 89 = REWIND) while the POWERNODE plays anything
  but the TV: play/pause both toggle (/Pause?toggle=1), next /Skip, prev /Back; swallowed so the TV app doesn't act too.
- Now playing (NowPlaying.java): cover + title + artist. Sources: POWERNODE /Status (phone/Spotify/radio, not the TV input)
  and media sessions of Spotify/YouTube Music on the TV (NowListener = notification listener, granted by build.sh with
  cmd notification allow_listener). Home: top right under the weather box, mirrored, same size as the screensaver; screensaver: mirrored (cover right) at the bottom of the clock group; a slot opens so clock/weather/credit glide up, then the song fades in (reverse when it stops); other apps: small
  card top right for 6 s on song change. Quick panel "Spotify: vis/skjul" replaces the Bluetooth tile.
  Home + screensaver: no box, a soft dark band behind it (NowPlaying.Mist): as tall as the cover, from its left edge to
  past the text, short soft edges, strongest at the cover (alpha 0xA6) and lighter to the right. BluOS text is XML-decoded.
- PS5 woke at 13:55 because of an install: Hjem died, Android put Sony's TV app (HDMI 1) in front and it sent the PS5 a
  CEC Play (04:44). build.sh now removes Sony's waiting TV app task before installing when Hjem/screensaver is on screen.
- Text outline (NowPlaying.Outlined: dark stroke under the letters + soft halo) on the song title/artist and the
  screensaver's photo name/photographer. Song changes cross-fade; fades avoid offscreen layers (they flashed brighter).
- Screensaver start with a song on the menu: the song glides (accelerate-decelerate, 2.6 s) from its menu spot
  (NowPlaying.homeRight/homeTop) to its place in the clock group, then clock/weather/credit fade in.
  Leaving: the dream is interactive; any key (not volume) ends it at once and notes where the song stood
  (NowPlaying.dreamRight/dreamTop); the menu, already usable, glides the song up from there to its spot in 1.7 s.
  Fades go per text/icon via NowPlaying.FadeText so text shadows fade along (no "pop").
- Entering the screensaver (user): no black. Pauseskærm fades the panel and tiles (photo stays), sets
  HjemDream.blackStartAt and starts Somnambulator from the panel window (no window animation); the dream opens on
  the same photo at the same brightness. While blackStartAt is fresh, HomeActivity.onResume leaves the tiles faded
  (the panel closing brings the menu forward for a moment). 4 s fallback brings the tiles back if no dream came. Leaving by key: rest + photo to black in 0.3 s, finish, blackLeaveAt; the menu starts
  black and fades photo + tiles in over 0.7 s while the song glides up.
  Testing note: `input keyevent 189/176` from adb is NOT caught by KeyService: Sony's own quick settings open.
- WHEN THE SCREENSAVER STARTS (found Dec 9 in /system/framework/services.jar): Sony patched PowerManagerService.
  `screen_off_timeout` is shown in dumpsys but NOT used for idle: Sony's mSonyUserActivityTimeout is read once at boot from
  the system property `persist.sys.activity.timer` (seconds, unset = default 300 = 5 min); after each user activity a
  message fires after that time (and com.sony.dtv.intent.action.USER_ACTIVITY_IDLE is broadcast), then "Nap time (uid 1000)"
  starts the screensaver. adb shell cannot setprop it (system only). Setting screen_off_timeout 15000 did nothing; it is
  back at 300000. The earlier "different timers" tests were on the emulator (plain Android, no Sony patch).
  To test the handover quickly on the TV: use Pauseskærm, or build Hjem with its own idle start.
- Now playing text width (user, Dec 9): on the menu the title/artist may reach left only to 28 px short of the rightmost app
  tile (HomeActivity.rightmostTile; the grid's frame spans the screen), then "…". Only the menu shortens (user): the
  screensaver glides down with the menu's width (NowPlaying.homeTextMax) and widens once landed (View_.widen crossfades).
  Leaving: the menu takes over with the full title and crossfades to its short one as the song starts rising
  (View_.fadeToMax; HomeActivity.nowGliding keeps noteNowSpot from snapping it short mid-glide).
- Photo change race (user, Dec 9: quick prev/next left the menu black): an older crossfade's end action cleared the layer
  that already held the newest photo. HomeActivity.photoGen: only the latest pick is shown/saved, fades on both layers are
  cancelled before a new one, and an old fade's end action does nothing once a newer photo took over.
- Text shadow in fades (user, Dec 9: outline "appears first, leaves last" on song + screensaver texts): Android keeps a
  semi-transparent shadow colour's own alpha, so it ignores fades of the text and of its parents. NowPlaying.FadeText now
  sets the paint's shadow itself each draw at base * e^3 (e = own alpha x all parents' alphas) and redraws when a parent's
  fade changes e (OnDrawListener). Note: the "outline" stroke pass draws in the TEXT colour (mCurTextColor reflection is
  denied on Android 10), so the visible dark edge is the shadow halo.
- Song card over other apps (Dec 9): shows 10 s (user). Bug fixed: the card's own window raised a TYPE_WINDOW_STATE_CHANGED
  for local.tv.hjem, KeyService.front became "Hjem" and every later card was skipped ("menu in front"). KeyService now
  ignores events from our package unless the class is an Activity; the card also checks the real front app
  (KeyService.frontNow via getRootInActiveWindow).
- Music hand-back extended (user: PS5 turning on while music played took the speakers for ARC): tvx coming to the front
  (KeyService -> AudioRoute.inputShown) counts like the TV waking: within 30 s, music that was playing is put back.
  Not when Hjem itself put the TV on (weAskedTvAt: Genopret lyd, toTv).

- "Genopret lyd" gentler (Dec 9): the TV keeps ARC established (and STREAM_MUSIC on hdmi_arc) while the POWERNODE plays
  Spotify/Bluetooth, so restore() now only switches the POWERNODE to its HDMI ARC input over Wi-Fi when ARC is up.
  Sony's speaker toggle (SoundFix: tv_speakers, 3 s, audio_system) is the fallback for ARC really down / POWERNODE silent.
  Sony's IAudioOutputService has nothing finer: setSpeakers just flips MtkTvConfig g_audio__aud_speaker, which makes
  the TV redo ARC; other calls are headphone type, TV+audio-device simultaneous sound, audio patch create/release.
  Logs: "HjemAudio: restore: HDMI ARC without the speaker toggle" or "restore: ARC down or no answer -> speaker toggle".
- Volume hold speed doubled (Dec 9): VolumeHold RATE0 4 steps/s, ACCEL 1 step/s² (was 2 / 0.5).
- TV2 Play consent loop (Dec 9): a "Reject All" at 21:21 got only half saved (OneTrust OT_CMP_LAST_CONSENTED_DATE empty ->
  server keeps saying "first launch", banner every start); TV2's AdobeConsentConfigurator restarts the app (lx.g:
  makeRestartActivityTask + System.exit) when the consent status flips, 0.5 s after the banner -> endless loop.
  Not caused by our disabled packages. Fixed keeping the login: adb backup (user confirms on TV), removed the 6 OneTrust/
  consent prefs from the tar, adb restore (user confirms). Backups: scratchpad tv2bak (tv2.ab.orig = untouched).
- "Gammel menu" is a real toggle again (user, Dec 9): LocalAdb.java = small adb client to the TV's own adbd
  (127.0.0.1:5555, persist.adb.tcp.port=5555), key in Hjem's files (adbkey); first use shows "Tillad fejlfinding?" on the TV
  (tick "Tillad altid"). Switcher.java: revert = everything in changed.txt back on (install-existing + pm enable),
  settings back (as restore.sh), home -> tvlauncher, KeyService + Hjem screensaver off; "Ny menu" app (in the old home)
  = apply all again. Keep Switcher.PKGS in step with changed.txt. Projectivy (uninstalled) is not brought back.

## Parents' reports after a few days (2026-12-12), fixes built but NOT installed (user not on the TV's Wi-Fi)
Install next time on the Wi-Fi: `cd hjem && ./build.sh install`. Then check the items below.
1. Volume jumps to 50 or 100, mostly overnight/morning. Likely cause: toTv() (SCREEN_ON) and "Genopret lyd" PUSHED the
   TV's number to the POWERNODE. That number can be 50 (our re-centring while the speakers played Spotify/Bluetooth) or
   another output's level (ARC not up yet after standby -> speaker/default index). Now: the speakers keep their level
   and the TV's number follows (syncTvToAmp). Also a guard: a TV number change > JUMP (6) in one broadcast is not a
   press -> not sent, logged "TV volume jumped a -> b". Check: `adb logcat -d | grep -E "HjemAudio.*(jumped|TV on)"`.
   If jumps still happen with no such line, the POWERNODE itself changes level (BluOS app/phone/CEC): look at its log.
2. SmartTube slows the whole TV after 15-20 min. Suspect on our side: NowListener followed EVERY media session; SmartTube
   updates its session constantly and each update made Hjem fetch its metadata incl. the thumbnail bitmap over binder.
   Now only music apps (NowPlaying.TV_MUSIC) are followed. Unknown if that was it: MemLog writes a line every 2 min
   while the screen is on (logcat tag HjemMem + /sdcard/Android/data/local.tv.hjem/files/memlog.txt): front app,
   MemAvailable, free, cached, swap used, Hjem's PSS. Pull after the parents watched SmartTube a while:
   `adb shell cat /sdcard/Android/data/local.tv.hjem/files/memlog.txt`. If availMB sinks during SmartTube and hjemMB
   stays flat, it's SmartTube (try its buffer/quality settings, e.g. lower video buffer, 1080p cap, no 60 fps).
   Correction: SmartTube's session has no bitmap (only ALBUM_ART_URI, PlaybackFragment.createMediaSession), so the
   thumbnail theory is unlikely. User: SmartTube never did this before Hjem, nor on his own TV; it needed a power cut.
   Structural difference: Hjem's process is never killed or trimmed (accessibility service bound = foreground-level
   while awake), unlike the stock launcher, and the TV was already tight (2.3 GB, ~500-700 MB free). So Hjem now
   releases its photos 10 s after another app takes over (HomeActivity.dropPhotos; reloads bg.jpg in onStart before
   the first frame; log "HjemMem: another app in front: photos released"). Check the return-home look for a flash.
   SmartTube has known leaks (GitHub issues #2806: 4K/60 fps playback leaks MB per second; "high" buffer; #3889, #5619)
   -> on the parents' 4K TV set SmartTube: video buffer low/medium, max quality 1080p (or 1440p), maybe no 60 fps.
   Bigger fix if still needed: run KeyService (+ AudioRoute/VolumeBar/card) in its own small process
   (android:process=":keys") so the home UI process can be trimmed like a normal launcher; needs NowPlaying/front
   state shared across processes, so only with the TV at hand.
3. TV button -> HDMI 1 while SmartTube played: its sound kept going until the video ended (Android TV doesn't pause apps
   for an input). Now KeyService, when com.sony.dtv.tvx comes to the front, pauses every PLAYING non-music media
   session (NowListener.pauseVideo: pause + stop). Via Home first it already stopped. Log: "HjemNow: input in front: stopped <pkg>". Spotify on the TV is left playing.

## Big update 2026-12-12 (built + emulator-tested, NOT yet on the TV; install with `cd hjem && ./build.sh install`)
- TWO PROCESSES (user: whole TV slowed down after 15-20 min, SmartTube is NOT to blame, 2+ years fine before Hjem):
  KeyService + NowListener run in ":keys" (manifest android:process). The accessibility binding pinned the WHOLE app
  (photos, menu) at foreground level; now only :keys is (emulator: keys ~33 MB, BFGS adj 100) and the menu/panel/
  screensaver process is a normal HOME process (adj 600) Android trims/clears like the stock launcher.
  Cross-process: Bridge.java (private broadcast with signature permission local.tv.hjem.INTERNAL main->keys:
  inputChosen, weAskedTv, wifiVolume, nowShown; file files/lastOther keys->main), Prefs MODE_MULTI_PROCESS (+commit
  for shared keys), NowPlaying runs its own POWERNODE + session watchers in the menu process only while the menu or
  screensaver shows the song (SessionWatch.java; stopped 5 s after). Panel stays in the menu process (user OK).
- PHOTOS (PhotoBuffer.java): max 5 on disk, all 1920x1080 JPEG q95: menuPrev, bg.jpg (on screen), menuNext,
  dreamCur, dreamNext, fetched ahead; .json meta per slot. Google photos requested at =w1920-h1080 (server resize,
  sharper). The TV draws apps at 1920x1080 (lcd_density 320), so 4K photos gain nothing. Offline: the screensaver
  rotates through the stored ones (emulator: "screensaver shows bg (offline rotation)"). Menu drops its photos 10 s
  after another app takes over and reloads bg.jpg in onStart.
- VOLUME (the scary 50/100): never pushes the TV's number to the speakers (TV follows the speakers); jumps > 6 in one
  broadcast ignored; screen off -> volume changes ignored; when playing the TV, a press moves the speakers only by the
  steps pressed, from the speakers' real level (log "TV number X far from speakers Y: steps only").
- HDMI input in front (window change, or the TV / input keys at the press: parents reach the PS5 with the TV button,
  Sony's TV app opens the last input HDMI 1) -> stopTvApps(): pause+stop EVERY playing local session (music too, user's rule); remote sessions
  (PLAYBACK_TYPE_REMOTE, e.g. Spotify app steering Spotify Connect on the POWERNODE) left alone.
- Hand-back (Bluetooth/Spotify on the POWERNODE keeps the speakers when an input grabs them): window 120 s after a
  wake/input OR any time com.sony.dtv.tvx is in front; blocked only by tvChosen (Hjem asked for the TV: Genopret lyd,
  TV-on with music paused); max 5 hand-backs / 5 min. (User: PS5 turned on while Bluetooth played -> ARC won; likely
  a second CEC grab after the old 30 s window, or HDMI 1 already in front so no input event.)
- POWERNODE watcher sleeps while the screen is off; on SCREEN_ON it reads the current status first, then continues.
- MemLog: every 2 min while screen on, keysMB + menuMB (-1 = menu process cleared) + system memory.
- Test on the TV after install: logcat -s HjemAudio HjemNow HjemPhoto HjemMem HjemBridge; PS5 on while phone
  Bluetooth plays; TV button from SmartTube/Spotify; volume after a night; return-home look (no flash).
- INSTALLED 2026-12-12 15:30 (user on the Wi-Fi). Both processes up: local.tv.hjem (menu, TOP/HOME) + :keys (BFGS).
  Before the update: old single Hjem process RSS 191 MB, alive 8.5 h, pinned (our fault: fixed by the split).
  Dropbox before update: 5 standby reboots overnight (known kernel-panic pattern, SystemUI InfoBoard crash first);
  SmartTube 32.68 (installed via sideload, last update 2026-10-27, unchanged) ANR x4 (Dec 11 20:13, 20:39, Dec 12
  09:06, 09:30) + 2 crashes (FinalizerWatchdog timeouts). ANR CPU: SmartTube main thread ~100% of a core in its own
  VideoGroupObjectAdapter.notifyOtherAdapters (static WeakHashSet of ALL adapters, walked on every row add, grows with
  process life) + GC waits; Hjem 0%, kswapd 2-4% (low memory pressure at that moment). SmartTube process had been alive
  5 h. Theory: after our debloat + Hjem, SmartTube lives far longer in the background (stock setup killed it often), so
  its registry grows -> slow. Option (not built): kill SmartTube's background process after a while in the background
  / at screen off (KILL_BACKGROUND_PROCESSES, normal permission). Compare with MemLog after a SmartTube evening.
  Sony com.sony.dtv.connecteddevicesettings crashes (NPE ConfiguredDevice.equals) = Sony bug, harmless.
- "Gammel menu" toggle TESTED on the TV 2026-12-12: approval given (Hjem's adb key now in adb_keys). Revert took ~1 min
  (first try failed: 30 s read timeout with no output -> now "echo on/off <pkg>" per package + 120 s per read).
  Result matched the baseline exactly (6 originally disabled pkgs left, Backdrop screensaver, animations 1.0,
  accessibility off). Bug found: :keys AudioRoute re-disabled HDMI-CEC volume during the revert -> fixed (revert turns
  the accessibility service off FIRST, KeyService.onUnbind -> AudioRoute.halt(), halted = no settings changes;
  start() resumes). "Ny menu" back: 35 disabled, home Hjem, KeyService, Wi-Fi volume, HjemDream - all correct.
  TODO: visible progress while it runs (~1 min of nothing on screen now).
- Diary.java (2026-12-12): lasting event log in :keys -> /sdcard/Android/data/local.tv.hjem/files/diary.txt (2x300 KB):
  all HjemAudio info lines, front changes, stopped apps, signal watch. logcat main is only 1 MB (~3 min on this TV!).
  Read: `adb shell cat /sdcard/Android/data/local.tv.hjem/files/diary.txt` (+ memlog.txt next to it).
- TV-button test PASSED (diary 15:44:15 "input in front: stopped org.smarttube.stable", 1 s before tvx in front).
  PS5 + phone music test: POWERNODE kept playing (Spotify Connect, vol 6); the moment itself was outside the log window.
- "Gammel menu" now shows a lasting message while switching ("… det tager omkring et minut"), ignores repeat presses;
  "Ny menu" repeats a toast every 3.5 s until done.
- SmartTube 4K test 2026-12-12 15:46-16:15 (user at the TV; 1080p video, then 4K VP9 17.9 Mbps from 15:47):
  MemAvailable flat 720-736 MB, SmartTube RSS flat ~340 MB, after the 15:56 install the menu process is NOT loaded
  while SmartTube is in front and :keys ~75 MB RSS (old single process: 191 MB pinned). One stutter at 16:05 with
  743 MB free, 310% CPU idle, 23 Mbps arriving (5 GHz, -58 dBm): decoder/stream moment, not the old lock-up.
  The parents' pattern (buffering more and more, then stuck, app couldn't be closed) = memory starvation; user: solved.
  Hold-to-repeat safeguard installed 15:56 (per-device resting KeyDowns, max 4 s / 25 steps).
