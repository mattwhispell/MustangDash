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
1. On the laptop: `git pull`, then `./gradlew assembleDebug` (needs `local.properties` and JDK 17, see CLAUDE.md).
   Install `app/build/outputs/apk/debug/app-debug.apk` on the Dynavin.
2. In the car: Probe tab → "Listen to CAN box" (McuTap) and drive a few minutes; use signals, doors, steering.
   Stop it, "Package logs", bring back `mcu_<time>.txt`. Then map cmd ids to ProtocolCmd names and decode the
   payloads; if useful, add a CAN-box data source next to the Innova one.
   If registration fails, check the service side (system_server services.vdex) for permission/caller checks.
3. Layout: the theme now lowers the density on wide screens that report less than ~820x470 dp (the Dynavin:
   1024x600 at 320 dpi → ~512x300 dp). Numbers auto-size to their tiles; the dashboard shows up to 12 tiles.
   Checked on the emulator at `wm size 1024x600` + `wm density 320` with demo data:
   `adb shell am start -n com.mustangdash.obd/.MainActivity --ez demo true` (debug builds only).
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
| `app/.../probe/HeadUnitProbe.kt` | Read-only head-unit survey for the CAN path (copies app oat/vdex + framework code) |
| `app/.../probe/McuTap.kt` | Passive listener on the `dynavinos` MCU service (register/unregister only), logs to mcu_<time>.txt |
| `app/.../ui/` | Compose UI: Dash, Data, Codes, Trip, Connect, Terminal, Probe (nav rail scrolls) |
| `app/src/test/.../ProtocolTest.kt` | Parser/decoder unit tests (8, all passing) |
| `tools/ble_probe.py` | PC BLE scanner + GATT dump + ELM probe |
| `tools/btsnoop_extract.py` | Pulls the app↔adapter conversation out of an HCI snoop log |

## Not verified yet
- The new logging, BT event logger, probe and export have only been compiled, not run on the Dynavin.
- Innova driver: works over SPP (car test 2026-11-29). The faster stream modes (50 ms, repeated RPM/speed) are untested.
  Unknown: the PID-list length limit and duplicate handling, and how `48` (link-up) answers with the
  ignition off. Diagnostics in Innova mode read MIL + monitors only (no code list, no clear).
- No real ELM327 has ever been connected, so live polling and the dashboard are untested end-to-end.
