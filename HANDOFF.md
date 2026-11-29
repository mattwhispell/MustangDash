# Handoff: status as of 2026-11-29 (evening)

## Pick up here
1. On the laptop: `git pull`, then `./gradlew assembleDebug` (needs `local.properties` and JDK 17, see CLAUDE.md).
   Install `app/build/outputs/apk/debug/app-debug.apk` on the Dynavin and grant the storage permission when asked.
2. In the car: drive once with the app connecting (this captures the link-drop logs). Then do the Probe tab steps
   (Path B) and send back the `MustangDash_<time>.zip` from `/sdcard/MustangDash/export/`.
3. For Path A, any one of these: an HCI snoop capture from an Android phone; the RepairSolutions2 APK file
   (pulled from a phone with `adb`, then decompiled on the PC, which needs no car); or, as a last resort,
   Android-x86 in a VM with a USB Bluetooth dongle passed through, on a laptop in the car. The stock Android
   Studio emulator can't use real Bluetooth.
4. Python for `tools/*.py`: `winget install Python.Python.3.12`, then `py -3.12 -m pip install bleak pyserial`.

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
| `app/.../obd/ObdManager.kt` | Scanning (classic-only when no BLE), connect/reconnect loop, init, fake-ELM detection, PID discovery, polling, trip, DTCs, VIN, terminal, BT event logger |
| `app/.../log/LogStore.kt` | Session log files, export zip + USB copy |
| `app/.../probe/HeadUnitProbe.kt` | Read-only head-unit survey for the CAN path |
| `app/.../ui/` | Compose UI: Dash, Data, Codes, Trip, Connect, Terminal, Probe (nav rail scrolls) |
| `app/src/test/.../ProtocolTest.kt` | Parser/decoder unit tests (8, all passing) |
| `tools/ble_probe.py` | PC BLE scanner + GATT dump + ELM probe |
| `tools/btsnoop_extract.py` | Pulls the app↔adapter conversation out of an HCI snoop log |

## Not verified yet
- The new logging, BT event logger, probe and export have only been compiled, not run on the Dynavin.
- `tools/btsnoop_extract.py` has not been run (no Python on the desktop PC used on 2026-11-29).
- No real ELM327 has ever been connected, so live polling and the dashboard are untested end-to-end.
