# Handoff: status as of 2026-11-29

## Goal
An Android app on the Dynavin 8 head unit that connects to the Bluetooth OBD2 adapter in the user's
2013 Mustang V6 and shows every stat it can: live gauges, trouble codes, and a trip computer.

## Hardware
| | |
|---|---|
| Car | 2013 Ford Mustang V6 coupe (3.7L Cyclone), CAN 11-bit 500k (ISO 15765-4), PCM at 7E0/7E8 |
| Head unit | Dynavin 8 (Android 9/10, landscape). App installs and runs on it. |
| Adapter | Hyper Tough HT500 (made by Innova, for the RepairSolutions2 app). UPC 4217300500. Label FCC ID 2ABN2RFBMS02 (RF-Star RF-BM-S02) |
| Adapter radio (actual) | **Feasycom FSC-BT825** dual-mode module, firmware 1.7.0, MAC `DC:0D:30:62:03:54` |
| Adapter names | **BLE: `CodeReader31C`**, **Classic: `OBDII`** (same MAC, same device) |

## Key finding: the HT500 is a fake ELM327
Probed from the PC over BLE (service FFF0: notify FFF1, write FFF2) while plugged into the running Mustang:
- `ATZ`/`ATI` → `ELM327 v1.3a`, `AT@1` → `OBDII to RS232 Interpreter`, `ATRV` → `14.5V` (real reading)
- **Every OBD request (`0100`, `010C`, `03`, `0902`, ...) gets NO reply at all**, in every format tried
  (spaces, CRLF, LF, `1` response-count suffix, forced `ATSP6`/`ATSP7`). A real ELM327 always answers
  something (`SEARCHING...`, `NO DATA`, ...).
- Unsupported AT commands get a fake `OK` (`ATDP`, `ATMA`, `ATBD`, `ATCS`, `ATPPS`), and `STI` (an STN-family
  command) returns `ELM327 v1.3a`. `ATZ` answers in 0.08s (a real chip takes ~1s).
- Conclusion: the BLE side only *identifies* as ELM327. RepairSolutions2 almost certainly uses Innova's own
  (likely binary) protocol for the actual data.

Raw logs: [tools/logs/](tools/logs/). The ad-hoc scripts that produced these results are in [tools/experiments/](tools/experiments/).

## Not finished: the Classic Bluetooth (SPP) side
- Windows has the adapter paired as `OBDII` with outgoing serial port **COM13**
  (`BTHENUM\{00001101-...}_LOCALMFG&0002\..._DC0D30620354_C00000000`).
- Opening COM13 with pyserial fails: `PermissionError(13, 'Access is denied.')`, even with BLE disconnected
  and the adapter advertising. The pairing may be stale. Next try: remove `OBDII` in Windows Bluetooth
  settings, re-pair it (PIN 1234 or 0000), then rerun [tools/experiments/spp.py](tools/experiments/spp.py).
- A raw RFCOMM socket attempt ([tools/experiments/rfcomm.py](tools/experiments/rfcomm.py), channels 1-5) was
  interrupted by the user before it printed results. Run it with `py -3.12 -u` so output isn't buffered.
- **Why it matters:** if the Classic side is a real ELM327, the Android app works as-is over SPP.

## Also unresolved: BLE on the Dynavin
On the Dynavin the app logged `BLE scan failed: 3` (SCAN_FAILED_INTERNAL_ERROR). The app now falls back to
the legacy LE scan, then classic discovery, and has "Restart Bluetooth" and "Connect to address" buttons.
**Not yet re-tested on the Dynavin.** Many head units' Bluetooth chips don't let apps use BLE; if so,
only Classic SPP (or a USB/Wi-Fi adapter) can work there.

## Options for next steps
1. Finish the Classic SPP probe on the PC (see above). If it's a real ELM327 → test the app on the Dynavin over Classic.
2. If both sides are fake: recommend a real ELM327 adapter, Classic SPP for the Dynavin (e.g. a genuine
   PIC18F25K80-based v1.5, or OBDLink LX/MX+), and/or add **USB serial** support to the app (`usb-serial-for-android`).
3. Reverse-engineering Innova's protocol (sniff RepairSolutions2 with Android HCI snoop log) is possible but a
   much bigger job. Ask the user before starting it.

## Code map
| Path | What |
|---|---|
| `app/.../transport/BleTransport.kt` | BLE GATT "UART". Auto-picks notify/write chars (FFF1/FFF2, FFE1, FFE4/FFE9, 2AF0/2AF1, Nordic UART, fallback) and logs the whole GATT table |
| `app/.../transport/ClassicTransport.kt` | SPP/RFCOMM, falls back to hidden `createRfcommSocket(1)` |
| `app/.../obd/Elm327.kt` | Command/response with `>` prompt, CAN multi-frame parsing |
| `app/.../obd/ObdManager.kt` | Scanning (+ fallbacks), connect/reconnect loop, init (`ATE0 ATL0 ATS0 ATH0 ATAT1 ATSP0`, then `ATSH7E0` on CAN), supported-PID discovery, fast/slow polling, trip computer + 0-60, DTC read/clear, readiness, VIN, terminal. Detects non-ELM adapters → `ConnState.NotElm` |
| `app/.../obd/Pids.kt` | Mode 01 PIDs + Ford mode 22 `221E1C` (6R80 trans temp, unverified on this car) |
| `app/.../obd/Dtc.kt` | DTC decode + descriptions |
| `app/.../ui/` | Compose UI: Dash (tach + 9 tiles), Data, Codes, Trip, Connect, Terminal |
| `app/src/test/.../ProtocolTest.kt` | Parser/decoder unit tests (8, all passing) |
| `tools/ble_probe.py` | PC BLE scanner + GATT dump + ELM probe (`--scan`, `--address`, `--no-probe`, `--all`) |

## Not verified yet
- No real ELM327 has ever been connected to the Android app, so live polling and the dashboard are untested end-to-end.
- The fallback scan path on the Dynavin is untested.
