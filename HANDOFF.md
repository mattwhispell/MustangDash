# Handoff: status as of 2026-11-29 (night)

## Car test 2026-11-29 16:16 (logs on the USB stick, not in the repo)
- **Innova protocol works over Classic SPP on the Dynavin.** 188 s of streaming, 1209 values (6.4/s), 0 bad
  checksums, all 34 requested PIDs answered. Idle: RPM 621-958, speed 0.
- One drop at 6 s: the head unit itself turned Bluetooth off/on (STATE 12→13→10→11→12) right after the iPhone
  disconnected. The app reconnected in 7 s. The head unit also pages 3 old iPhones + "OBDII" every ~10 s.
- Measured timing at interval 100 ms: one value every ~95 ms, ~0.3 s pause per round, and each PID-list swap
  (46 00 / 43 / 42 / 46 01) costs ~1.2 s with no data. RPM refreshed only every 1.25 s.
- Probe found `com.dnv.dnv_canlog` / `dnv_vehicle` / `dnv_obc` (system uid), `/dev/ttyMT3` (mode 666, touched at
  16:18 when the CAN logger ran), binder `dynavinos` (android.dynavin.IDynavinOsManager), SELinux **Permissive**,
  userdebug build, density 320. Their APKs have no classes.dex (pre-optimized): code is in `oat/arm/*.vdex`.
  Don't read ttyMT3 blind: a second reader would steal bytes from the system's own reader.

## Car test 2026-11-29 16:44-17:11 (second drive)
- Fast stream mode works: **50 ms with RPM/speed repeated, ~10.2 values/s** (was 6.4), every window, no fallback.
- iPhone + adapter ran together fine (16:55-17:04). The drops all come from the head unit restarting its own
  Bluetooth: on every iPhone disconnect, and ~10 s after some iPhone connects (16:52, 17:09). At 16:52 it stayed
  off ~76 s and turned itself off again after a manual restart. Reconnect now waits for BT and goes at once.
- Dynavin CAN logger: you type up to 15 CAN IDs on a keypad; its export (canLog.zip) only held the ID list
  (201 420 230). /sdcard/DVNCAN1 stayed empty.
- **Head-unit CAN path found (code read from the vdex files):** framework class android.dynavin.IDynavinOsManager
  (service `dynavinos`, in system_server) owns the MCU serial link. `RPC_RequestMcuInfoChangedListener(IMcuListener,
  String)` fans every MCU message out as `McuOriginalInfo` (cmdId, cmdType, length, bytes). ProtocolCmd names
  include E_ProtOS_Can_ObcData, _Angle, _AirInfo, _Warn, _*PdcData, _Key, _ILLValue, ExCanBox_*. Scratch tools
  used: vdex→dex by scanning for `dex\n0` magic, then fix checksum/SHA1, then `dexdump -d`
  (instructions are quickened, so names/fields only).

## Pick up here
0. **Overnight 2026-11-29/30** (branch `overnight-2026-11-30`, see [docs/overnight-report.md](docs/overnight-report.md)):
   G-meter fixed for the real ~0.76 s speed rate; the HT500 drops duplicate PIDs from a stream list (so a shorter
   list is the only way to faster updates → Performance focus mode); module-scan late/truncated replies handled;
   warnings banner, shift light, night dim, saved trips (drive / fill-up / trip A / history), drive recorder CSVs,
   rolling 5-60 mph timer (arms under 5 mph without a stop), drive chart (Tools → Drives), fuel calibration from the
   pumped amount (TripBook.learn), warnings ignore stale readings (ObdManager.valueAgeMs), fast readings cleared
   when the engine stops, Performance focus alternates 60 s short list / 15 s normal list (so temps keep updating).
   Session 3: stream-loop scheduling rules live in `obd/StreamPlan.kt` (pure, tested); Trip page range to empty
   (`TripBook.rangeKm`, 16 gal tank); best 0-60 / 5-60 saved in prefs (`Motion.loadBests`), every run logged ("Run: ...").
   Session 4: range in the Drive page fuel tile, "Fuel low" warning (Setup → Fuel below, default 10%), MotionBestsTest; 0-60 start from the first two moving samples (`Motion.refineLaunch`, only if the first is 3+ km/h);
   gear drops the held gear when rpm/km/h jumps well above it.
   Session 5: power-off broadcast saves trips (`TripLog.saveNow`) and flushes the drive CSV (`DriveRecorder.flushNow`)
   before the USB copy; quick-boot receivers registered exported; Trip tab says "Last drive" for a stale drive; PidDecodeTest.
   Coolant/voltage take turns in one slow slot every window (`StreamPlan.PRIORITY_SLOW`; coolant was ~3 min apart);
   the overdue service read while moving reads trans + MIL only (`StreamPlan.serviceReadsTires`); warnings accept trans
   temp 16 min old while running, fuel level 30 min.
   Replay car logs: `tools/log_extract.py` → CSVs, then `MUSTANGDASH_REPLAY_DIR=<dir> ./gradlew testDebugUnitTest --tests '*DriveReplayTest*'`.
1. On the laptop: `git pull`, then `./gradlew assembleDebug` (needs `local.properties` and JDK 17, see CLAUDE.md).
   Install `app/build/outputs/apk/debug/app-debug.apk` on the Dynavin.
2. Done 2026-11-29: guided CAN-box capture (decoded in [docs/dynavin-mcu-protocol.md](docs/dynavin-mcu-protocol.md): the
   CAN box only forwards headlights, reverse, keys, climate and outside temp) and an iPhone capture (full scan and
   module codes decoded in [docs/innova-protocol.md](docs/innova-protocol.md); tire items came back "not available").
   Tire pressures: decoded from a capture after a drive (19:00) and added (Vehicle page, read every 5 min
   between stream windows, ~15 s pause in live data each time). Trans temp comes from the same read (item 2B).
   Open: which rear tire is item 30 vs 32 (both read 35 psi); confirm when the rears differ.
   Night of 2026-11-29: module trouble codes on the Codes page (HT500 module scan); gear estimated from rpm/speed
   (`obd/Gear.kt`, 6R80 ratios × learned k ≈ 21; the CAN box sends no gear, checked while shifting 1-2-3 with
   SelectShift); G-meter fixed (the 32 g came from fitting a line through speed frames that arrive milliseconds
   apart: now ≥4 points over ≥0.7 s, capped at 1.3 g, smoothed); timers interpolate threshold crossings, drop runs
   with >2 s data gaps, and the stream doesn't swap lists or read tires during a run. The head unit has no
   accelerometer (probe: 0 sensors). Head-unit clock is GMT-4 (1 h ahead of the user's EST).
   Decoded the leftovers (see docs/dynavin-mcu-protocol.md "Layouts from Dynavin's own structs" and
   docs/innova-protocol.md "Other commands"): full heartbeat bit map, sound settings, MCU on-time, climate struct
   order, HT500 `01` = freeze frame, `4A` = VIN + vehicle ids. Added PIDs 03 (fuel system) and 32 (EVAP pressure).
   Still unknown: HT500 `3F`, tire status items 4B-4E (2.0), climate bytes 0-2 bit positions.
   Climate control + winter mode (`climate/ClimateControl.kt`): Vehicle page buttons and a winter routine
   (max defrost, rear defrost, temp + to HI when outside ≤ 32/40/50 °F, once per car start; optional auto-open)
   send E_ProtOS_Can_Air_Control through the one allowed write (`McuTap.sendClimate`). Confirmed working on the car.
   Winter mode now: front defrost only (0x21), rear defrost, temp to HI, optional fan level, threshold per °F.
   Auto-open didn't work on the car: quick boot force-stops the app at power-off (see dynavin doc).
   Logs auto-mirror to the USB stick every minute and on PREQB_POWEROFF (`LogStore.syncToUsb`); debug builds also
   auto-record the CAN box every session and auto-run the probe (≤ every 6 h, no more file copying).
   USB mirror works: files land in `<stick>/Android/data/com.mustangdash.obd/files/MustangDash/` (apps can't write
   the stick's root on this unit). It copies both log folders (app-private before the storage permission, then
   /sdcard/MustangDash). Quick boot's whitelist (/system/etc/qb_list.xml) has no room for us without root, and
   lists `com.dnv.dnv_air` (Dynavin's own climate app, installed): a recording while using it would show its
   exact climate messages.
3. UI overhaul (2026-11-29 evening): dark red/black cluster theme (Roboto Condensed numbers), pages Drive,
   Performance, Engine, Trip, Vehicle, Codes, CarPlay, Setup, Tools. The theme lowers the density on wide screens
   that report less than ~800x470 dp (Dynavin 1024x600 at 320 dpi → density ~1.28). Every page is laid out to fit
   without scrolling (only Engine, Setup's right column and the logs scroll). Checked on the emulator at
   1024x600/320 and 800x480/160 with demo data:
   `adb shell am start -n com.mustangdash.obd/.MainActivity --ez demo true` (debug builds only).
   - The CAN box listener (McuTap) now starts with the app and feeds `CarBus` (Vehicle page); recording to a file is
     Tools → CAN box. Still listen-only.
   - `motion/Motion.kt`: longitudinal g from the OBD speed slope, lateral g from GPS turn rate (heading worked out
     from positions), accelerometer used only if present (auto-aligned). Run timers. The session log now lists
     the device's sensors at startup ("Sensors (n): ..."), which tells us if the Dynavin has an accelerometer.
   - CarPlay: ZLINK5 (`com.zjinnova.zlink`, system app) owns the iPhone link, video and touch, so it can't be
     embedded. The CarPlay rail button launches it; optional overlay mini gauges (SYSTEM_ALERT_WINDOW) float on top.
     Wired CarPlay with Bluetooth still on is untested (wireless turns Bluetooth off).
4. Python: the desktop has Store Python 3.13 (`python3.13`); laptop: `winget install Python.Python.3.12`,
   then `py -3.12 -m pip install bleak pyserial`.

## Goal
An Android app on the Dynavin 8 head unit that shows every stat it can get from the user's 2013 Mustang V6:
live gauges, trouble codes, and a trip computer.

## Hardware
| | |
|---|---|
| Car | 2013 Ford Mustang V6 coupe (3.7L Cyclone), CAN 11-bit 500k (ISO 15765-4), PCM at 7E0/7E8 |
| Head unit | Dynavin 8, **actually `alps 8227L_demo` (MediaTek MT8227L), Android 8.1.0 (API 27)**, landscape. **No BLE**: `FEATURE_BLUETOOTH_LE=false`, LE scans fail with error 3. Only Classic Bluetooth works. |
| Adapter | Hyper Tough HT500 (made by Innova, for the RepairSolutions2 app). UPC 4217300500. Label FCC ID 2ABN2RFBMS02 (RF-Star RF-BM-S02) |
| Adapter radio (actual) | **Feasycom FSC-BT825** dual-mode module, firmware 1.7.0, MAC `DC:0D:30:62:03:54` |
| Adapter names | **BLE: `CodeReader31C`**, **Classic: `OBDII`** (same MAC, same device) |

## Key finding: the HT500 is a fake ELM327 on BOTH Bluetooth sides
- **BLE** (probed from the PC, service FFF0: notify FFF1, write FFF2): `ATZ`/`ATI` → `ELM327 v1.3a`,
  `AT@1` → `OBDII to RS232 Interpreter`, `ATRV` → `14.5V`, unsupported AT commands get a fake `OK`.
  **Every OBD request (`0100`, `010C`, `03`, `0902`, ...) gets no reply at all**, in every format tried.
- **Classic SPP** (from the Dynavin, 2026-11-29, engine running): connects, `ATZ` → `ELM327 v1.3a`,
  `ATE0 ATL0 ATS0 ATH0 ATAT1 ATSP0` → `OK`, `ATRV` → `14.5V`, and `0100` → **0 bytes** (12s timeout), every time.
  Same behaviour as BLE: both radios bridge to the same Innova MCU, which only fakes the ELM327 identity.
- A real ELM327 always answers `0100` with something (`SEARCHING...`, `NO DATA`, data). The app now detects
  this case (`ConnState.ObdIgnored`: silent `0100` twice while ATRV ≥ 13.0V) and says so in the status bar.
- So the battery voltage (ATRV, read by the adapter itself) is the only data this adapter gives over ELM327.
  Everything else needs Innova's private protocol (see "Path A").

Raw PC logs: [tools/logs/](tools/logs/). Ad-hoc PC scripts: [tools/experiments/](tools/experiments/).

**2026-11-29: the private protocol is decoded** from an iPhone capture of RepairSolutions2 (BLE). It streams
standard Mode 01 PIDs (RPM, speed, coolant, load, MAF, throttle, fuel level...) inside simple `AD`/`DA` frames.
See [docs/innova-protocol.md](docs/innova-protocol.md). Still to check: the same frames over Classic SPP.

## Link drops on the Dynavin ("connects, gets voltage, then loses the link")
Observed: `SPP: connected` 17:02:20 → init OK → `0100` sent → `Link lost` 17:02:29 (~9s), then the reconnect
worked and later sessions stayed up for minutes. The old code threw away the reason. Now logged:
- SPP reader: seconds connected, bytes received, and the IOException text (or "remote closed").
- **Every Bluetooth ACL/profile event on the head unit** (any device, incl. the phone's hands-free/A2DP-sink
  links). Leading hypothesis: the drop happens when the user's phone auto-connects to the head unit after
  start-up (single-radio MT8227L units often drop other links then). The next session log will confirm or refute it.
- A dropped link now fails the in-flight command at once (no 12s wait for a dead `0100`).

## On-device logs (new)
`LogStore` writes every log line, raw TX/RX bytes (hex + ASCII, file only), BT events and crashes to
**`/sdcard/MustangDash/logs/session_<time>.txt`** (falls back to `/sdcard/Android/data/com.mustangdash.obd/files/MustangDash/`
if storage permission is denied). Probe tab → "Package logs for sending" zips everything to
`/sdcard/MustangDash/export/MustangDash_<time>.zip`, and copies it to a USB stick if apps can write there.

## Path A: get real data from the HT500 (needs the user's phone)
Reverse-engineer Innova's protocol from a capture of RepairSolutions2:
1. Android phone: Developer options → "Enable Bluetooth HCI snoop log" → toggle Bluetooth off/on.
2. Open RepairSolutions2, connect to the adapter (engine running), view live data for ~1 minute, read codes once.
3. Get the log: `adb bugreport` (zip has `FS/data/misc/bluetooth/logs/btsnoop_hci.log`) or copy
   `/sdcard/btsnoop_hci.log` on older phones.
4. `py -3.12 tools/btsnoop_extract.py btsnoop_hci.log --addr DC:0D:30:62:03:54 --out conv.txt` prints the
   ATT write/notify and RFCOMM payloads. **Written but untested on a real capture** (the PC used on 2026-11-29
   has no Python; run it on the machine with `py -3.12`).
If RepairSolutions2 talks over SPP (or the same bytes work over SPP), the Dynavin can use it. iPhone-only users
would need a Mac + PacketLogger instead. nRF Connect alone won't reveal the protocol: the GATT table is already known.

## Path B: tap the head unit's own CAN feed (no adapter needed)
The Dynavin has built-in "CAN analyzer" and "CAN logger" apps, so some CAN data (probably from the CAN box
behind the radio harness, likely the Mustang's MS-CAN at 125k, where the cluster rebroadcasts RPM, speed,
temps, etc.) already reaches Android. Need to learn *how*: serial port (`/dev/ttyMT*`/`ttyS*`), vendor
binder service, content provider, broadcasts, or log files.
- New **Probe tab** → "Run head-unit probe" writes `/sdcard/MustangDash/probe_<time>/`: Build + getprop,
  `/dev` listing with SELinux labels and which nodes this app can open, SocketCAN check, all binder services
  with interface descriptors, installed packages, full components of CAN/MCU-looking apps, **copies of their
  APKs** (`apks/`), CAN-named files on storage (`found_files/`), and logcat. Read-only: it never opens a device
  or writes to the car.
- User steps: run probe → open the built-in CAN logger and log for a minute → run probe again → package → send zip.
- Next (on the PC): decompile `apks/*.apk` (`build-tools/*/aapt dump xmltree`, `dexdump`, or jadx) to find the
  data source, then add a `CanTransport`/data source to the app.

## Code map
| Path | What |
|---|---|
| `app/.../transport/BleTransport.kt` | BLE GATT "UART" (unused on the Dynavin: no BLE) |
| `app/.../transport/ClassicTransport.kt` | SPP/RFCOMM, falls back to hidden `createRfcommSocket(1)`; reports why/when the link dropped |
| `app/.../obd/Elm327.kt` | Command/response with `>` prompt, CAN multi-frame parsing, raw TX/RX trace hook, fail-fast on link loss |
| `app/.../obd/Innova.kt` | Innova framing/checksum, frame parser, read-only command allow list, driver (probe, VIN, link-up, supported PIDs, streaming, one-shot reads, battery) |
| `app/.../obd/ObdManager.kt` | Scanning (classic-only when no BLE), connect/reconnect loop, init, fake-ELM detection, PID discovery, polling, trip, DTCs, VIN, terminal, BT event logger |
| `app/.../log/LogStore.kt` | Session log files, export zip + USB copy |
| `app/.../probe/HeadUnitProbe.kt` | Read-only head-unit survey (services, devices, sensors, packages; no more code copying) |
| `app/.../probe/McuTap.kt` | Passive listener on the `dynavinos` MCU service (register only), feeds CarBus; optional recording |
| `app/.../probe/CarBus.kt` | `McuDecode` (heartbeat, outside temp, climate, keys) + live `CarState` |
| `app/.../motion/Motion.kt` | G-meter (OBD speed + GPS, optional accelerometer) and run timers |
| `app/.../carplay/CarPlay.kt` | Launch ZLINK5 + the floating mini-gauge overlay |
| `app/.../ui/` | Theme, Components, Gauges (tach, arc, G-meter, compass), Drive/Engine/Vehicle/Setup screen files |
| `app/src/test/` | ProtocolTest, InnovaProtocolTest, McuDecodeTest, MotionTest (21 tests, all passing) |
| `tools/ble_probe.py` | PC BLE scanner + GATT dump + ELM probe |
| `tools/btsnoop_extract.py` | Pulls the app↔adapter conversation out of an HCI snoop log |

## Not verified yet
- The new logging, BT event logger, probe and export have only been compiled, not run on the Dynavin.
- Innova driver: works over SPP (car test 2026-11-29). The faster stream modes (50 ms, repeated RPM/speed) are untested.
  Unknown: the PID-list length limit and duplicate handling, and how `48` (link-up) answers with the
  ignition off. Diagnostics in Innova mode read MIL + monitors only (no code list, no clear).
- No real ELM327 has ever been connected, so live polling and the dashboard are untested end-to-end.
