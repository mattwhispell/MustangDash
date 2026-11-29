# HT500 / Innova private protocol (decoded 2026-11-29)

Source: iPhone Bluetooth capture of RepairSolutions2 talking to the HT500 over **BLE** (service FFF0,
app writes FFF2 = handle 0x000E, adapter notifies on FFF1 = handle 0x000B, CCCD 0x000C).
Decoded conversation (VIN removed): [tools/logs/iphone_repairsolutions2_ble_2026-11-29.txt](../tools/logs/iphone_repairsolutions2_ble_2026-11-29.txt).
Made with `tools/btsnoop_extract.py <bluetoothd-hci-latest.pklg> --addr DC:0D:30:62:03:54`.

No pairing, no encryption, no login/challenge: the app sends commands straight away.

Implemented in `app/src/main/java/com/mustangdash/obd/obd/Innova.kt` (tests: `InnovaProtocolTest`).

**Not yet tested over Classic SPP.** The Dynavin has no BLE, so the next step is checking that the same
frames work on the SPP side ("OBDII"). Both radios bridge to the same MCU, so this is likely.

## Framing

| Direction | Layout | Checksum |
|---|---|---|
| App → adapter | `AD` `cmd` `len:u8` `payload[len]` `sum` | low byte of the sum of all preceding bytes |
| Adapter → app (data) | `DA` `cmd` `len:u16 LE` `payload[len]` `sum` | same |
| Adapter → app (status) | `DD` `cmd` `02 00` `code:u16` `sum` | same |

- A reply's `cmd` is normally the request `cmd + 1` (E1→E2, 40→41, 41→42, 3C→3D, 4A→4B, 80→81, 01→02, E7→E8).
- Status `DD <cmd+1> 02 00 C1 00` = OK/ack. Seen errors: `DD 62 02 00 C2 05` (reply to some `61` requests).
- `DD C3 02 00 00 00 A2` arrives unsolicited about every 17.7 s while connected (heartbeat).
- Long replies (`01`→`02`, `80`→`81`) span several BLE notifications; reassemble by `len`.

Example: `AD 42 04 32 00 01 13 39`. Sum `AD+42+04+32+00+01+13 = 0x139`, so the checksum byte is `39`.

## Commands seen (all read-only in this capture)

| Cmd | Payload | Reply | Meaning |
|---|---|---|---|
| `E1` | — | `DA E2` 32 bytes: two 16-byte ASCII fields `V01.00.15`, `V01.05.01` | firmware versions |
| `E5` | — | `DA E6` 16 bytes | adapter ID / serial (no challenge follows) |
| `E7` | — | `DA E8 02 00 1C 03` | unknown, sent at disconnect |
| `40` | — | `DA 41` 17 bytes ASCII | **VIN** |
| `47` | — | `DD 48 C1 00` | link-up step 1 (ack) |
| `48` | — | `DD 49 C1 00` after **~5 s** | link-up step 2: connect to the car (protocol search) |
| `41` | — | `DA 42` list of PID bytes | **supported Mode 01 PIDs** (Mustang: 01 03 04 05 06 07 08 09 0C 0D 0E 0F 10 11 13 15 19 1C 1F 21 2E 2F 30 31 32 33 34 38 3C 3D 41 42 43 44 45 46 47 49 4A 4C) |
| `43` | — | `DD 44 C1 00` | clear the PID list / stop |
| `42` | `interval:u16 LE` `flag:u8` `pid...` | `DD 43 C1 00` | set the PID list (`interval` 0x32 for one-shot, 0x64 for streaming; `flag` 01 or 00, no visible difference) |
| `45` | — | one `DA 46` frame | read the PID list once |
| `46` | `01` = start, `00` = stop | `DD 47 C1 00`, then `DA 46` frames | **start/stop live streaming** |
| `3C` | `02` | `DA 3D 02 00 <u16 LE mV>` | battery voltage (`43 38` = 0x3843 = 14403 mV) |
| `4A` | `06 00` | `DA 4B` 32 bytes, includes the VIN | vehicle/session info |
| `01` | — | `DA 02` ~1.5 KB | big status block (likely DTCs / readiness / monitors), not decoded |
| `3F` | — | `DA 40 07 00 03 00 07 00 0A 00 00` | unknown (counts?), sent once after `01` |
| `61` | `<id> 04` | `DA 62 00 00` or `DD 62 C2 05` | unknown lookups (ids 19 1D 37 2B 2F 30..91), not needed |
| `80` | 12–16 bytes | `DA 81` long | enhanced/manufacturer data requests, not decoded |

## Live data frames

`DA 46 <len> 00 01 <pid> <A> [<B>]  sum`. `len` = 2 + number of data bytes. `01` is the OBD mode, and A/B
are the standard SAE J1979 Mode 01 data bytes, so the usual formulas apply. Examples from the capture
(engine idling):

| Frame | PID | Value |
|---|---|---|
| `DA 46 04 00 01 0C 0A 20 5B` | 0C RPM | (0x0A·256 + 0x20)/4 = **648 rpm** |
| `DA 46 03 00 01 05 71 9A` | 05 coolant | 0x71 − 40 = **73 °C** |
| `DA 46 03 00 01 04 6B 93` | 04 load | 0x6B·100/255 = **42 %** |
| `DA 46 03 00 01 0D 00 31` | 0D speed | **0 km/h** |
| `DA 46 04 00 01 10 01 E8 1E` | 10 MAF | 0x01E8/100 = **4.88 g/s** |
| `DA 46 03 00 01 11 24 59` | 11 throttle | 0x24·100/255 = **14 %** |
| `DA 46 03 00 01 2F E2 35` | 2F fuel level | **89 %** |
| `DA 46 03 00 01 46 31 9B` | 46 ambient | **9 °C** |
| `DA 46 04 00 01 31 1C 5D CF` | 31 distance since codes cleared | **7261 km** |

Streaming cycles through the PID list at about **7 PIDs per second in total** (a 7-PID list refreshes
about once a second).

## Minimal session for MustangDash

1. (BLE only) enable notifications: write `01 00` to the FFF1 CCCD.
2. `AD E1 00 8E`: wait for `DA E2` (alive + firmware versions).
3. `AD 40 00 ED`: VIN.
4. `AD 47 00 F4`, then `AD 48 00 F5`: wait up to ~10 s for `DD 49 ... C1 00` (car connected).
5. `AD 41 00 EE`: supported PIDs.
6. `AD 43 00 F0`, then `AD 42 <n+3> 64 00 01 <pids...> <sum>`, then `AD 46 01 01 F5`.
7. Parse `DA 46` frames until done, then `AD 46 01 00 F4`.

Unknown commands (`01`, `3F`, `61`, `80`) stay unused until we know they can't change anything on the
car (for example, clear codes).
