# Handoff: Windows PC listener for TV on/off

Give this whole file to Claude Code on the Windows PC.

## Background
- The PC is connected to a TCL Google TV over HDMI (TV input HDMI 1). The PC also has other monitors.
- About 10 minutes after the TV goes into standby (and from time to time after that), TCL's firmware wakes the TV
  for ~10 s with the screen off. During this the TV's HDMI port re-initialises, so Windows sees the TV connect and
  disconnect, and the **other monitors blip/stutter**. This can't be fixed on the TV (locked firmware, no root).
- Fix: keep the TV **disabled** in Windows' display layout while the TV is off, and only extend the desktop onto it
  when the TV is really on. Windows then has nothing to re-arrange during the dark wakes.
- Test first: with the TV disconnected in Display settings ("Disconnect this display"), check that the blip no longer
  happens ~10 min after turning the TV off. If it still blips, this approach won't help → use an HDMI EDID emulator instead.

## What the TV sends (already built and installed)
- UDP packets from the TV **192.168.1.100** to this PC **192.168.1.150**, port **47800**.
- Payload: plain ASCII `TV_ON` or `TV_OFF`.
- `TV_ON` is sent when the TV screen really turns on (repeated at 0, 2, 5, 10 s because Wi-Fi may still be
  reconnecting), and after the TV boots. `TV_OFF` is sent when the screen turns off (repeated at 0, 0.5, 1.5 s).
- Dark wakes never send anything. Repeats are expected, so the listener must be idempotent.
- The PC firewall currently blocks inbound traffic (network probably set to "Public").

## What to build on the PC
1. Download NirSoft **MultiMonitorTool** (free, https://www.nirsoft.net/utils/multi_monitor_tool.html) to e.g.
   `C:\Tools\MultiMonitorTool\`.
2. Save two layouts:
   - TV on and extended the way the user likes: `MultiMonitorTool.exe /SaveConfig C:\Tools\tv\tv_on.cfg`
   - TV disconnected, other monitors as normal: `MultiMonitorTool.exe /SaveConfig C:\Tools\tv\tv_off.cfg`
   (`/LoadConfig` restores positions/primary. Alternative: `/enable` / `/disable` with the TV's monitor name/ID.)
3. Firewall rule (admin PowerShell):
   `New-NetFirewallRule -DisplayName "TV display listener" -Direction Inbound -Protocol UDP -LocalPort 47800 -RemoteAddress 192.168.1.100 -Action Allow -Profile Any`
4. Listener script, e.g. `C:\Tools\tv\tv_listener.ps1` (draft below; verify and adapt).
5. Run it hidden at logon: Task Scheduler → "At log on" → `powershell.exe -WindowStyle Hidden -ExecutionPolicy Bypass -File C:\Tools\tv\tv_listener.ps1`.
6. Test: turn TV on → desktop extends onto TV within a few seconds; turn TV off → TV removed from layout;
   wait ~12 min with TV off → no blip on the other monitors.

### Draft listener (PowerShell)
```powershell
$mmt   = "C:\Tools\MultiMonitorTool\MultiMonitorTool.exe"
$onCfg = "C:\Tools\tv\tv_on.cfg"; $offCfg = "C:\Tools\tv\tv_off.cfg"
$log   = "C:\Tools\tv\tv_listener.log"
$udp   = New-Object System.Net.Sockets.UdpClient 47800
$ep    = New-Object System.Net.IPEndPoint([System.Net.IPAddress]::Any, 0)
$state = ""
while ($true) {
    $bytes = $udp.Receive([ref]$ep)
    if ($ep.Address.ToString() -ne "192.168.1.100") { continue }
    $msg = [System.Text.Encoding]::ASCII.GetString($bytes).Trim()
    if ($msg -eq $state) { continue }                       # repeats are expected
    if ($msg -eq "TV_ON")  { & $mmt /LoadConfig $onCfg;  $state = $msg }
    elseif ($msg -eq "TV_OFF") { & $mmt /LoadConfig $offCfg; $state = $msg }
    else { continue }
    Add-Content $log "$(Get-Date -Format s) $msg"
}
```

## Notes
- If the TV's IP or the PC's IP changes: TV side is `PC_HOST`/`PC_PORT` in
  `~/Documents/GitHub/tv-cleanup/quickpanel/src/local/tv/quickpanel/KeyService.java` on the Linux laptop (rebuild with `./build.sh install`).
  The TV has a static IP 192.168.1.100; router DHCP reservations: TV 4c:6b:b8:30:c6:af → .100, PC bc:fc:e7:b3:70:ad → .150.
- The TV also auto-switches to HDMI 1 when the PC wakes etc. That's independent of this.
