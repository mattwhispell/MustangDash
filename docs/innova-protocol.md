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

## Module scan (`80` → `81`), decoded later on 2026-11-29

`80` is an envelope for "service" requests. Payload: `04 00 00 00` `<u32 LE service>` `04 00` `<sub> <arg> 00 FF FF`
(the first variant has a different tail). In the capture:

| Request (after `AD 80 <len>`) | Reply | Meaning (inferred) |
|---|---|---|
| `04 00 00 00 64 00 00 00 00 01 …` | none seen | start of scan? |
| `04 00 00 00 65 00 00 00 04 00 03 00` | `DA 81`, 81 bytes | **module list**: 15 module ids `01 02 1F 10 4C 62 4E 4F 4D 5A 4B 54 3F 1C 50`, each followed by `00 01 FF FF` |
| `… 65 … 04 00 05 <module> 00 FF FF` | 261 bytes, or `02 00 00 00 11 00 00` (no answer) | **read that module's trouble codes**: e.g. module 02 → `26 01 04 91 E8 16 08 11` (1 code), module 50 → `26 02 04 F0 03 16 48 11 C4 01 68 08 11` (2 codes) |
| `… 65 … 04 00 06 <module> 00 FF FF` | `01 00 00 00 AA AA` | sent only for the modules that had codes (02, 4B, 50) → **very likely ERASE CODES**. Never send. |
| `AD 01 00 AE` | `DA 02`, ~2.5 KB | table of `02 <pid> <offset> 00 <len>` entries: probably a freeze-frame / PID snapshot |

So `80` must never be allow-listed as a whole: sub-command `06` appears to clear codes. Tire pressures (which the
user sees after a full scan in RepairSolutions2) are not visibly in these replies; they need a capture of the
app's tire-pressure screen to find the exact request, which could then be allow-listed by exact payload.

### Second capture (17:49-18:01, with screenshots): sub `05` reply decoded

From `tools/btsnoop_extract.py` output, with the long replies reassembled by `len`. Engine idling, parked.

Sub `05 <module>` reply (261 bytes) = `00 01 00 00 AA FF FF` `<module> 00` `<x> <y> 00` `<CAN response id:u16 LE>`
`00 00` `<n> 00 04` then DTC records of 5 bytes: `<DTC hi> <DTC mid> <failure type> <UDS status> 11`.
A module that doesn't answer replies `02 00 00 00 11 00 00` after ~5.5 s.

| Module | CAN reply id | RepairSolutions2 name (inferred) | Records |
|---|---|---|---|
| 01 | 0x7E8 | Engine (PCM) | none |
| 02 | 0x768 | ABS | `91 E8 16 08` = B11E8-16 (top bits `10` = B), status 08 |
| 1F | 0x73F | Airbags (RCM) | none |
| 62 | 0x7BF | probably TPMS | none |
| 4D | 0x72E | Body Control Module | none |
| 4B | 0x73B | HVAC | `C2 56 00 08` = U0256-00 (lost comms with front controls module), status 08 |
| 54 | 0x728 | probably instrument cluster | none |
| 3F | 0x76D | Occupant Classification | none |
| 50 | 0x738 | Power Steering | `F0 03 16 48` = U3003-16 (battery voltage low), status 48; `C4 01 68 08` = U0401-68 (bad data from PCM), status 08 |
| 10 4C 4E 4F 5A 1C | — | not fitted | no answer |

UDS status 08 = "confirmed earlier, not failing now", which is why RepairSolutions2 showed **No Codes** for every
module. DTC bytes follow SAE J2012: top 2 bits of the first byte = P/C/B/U.

**In MustangDash (2026-11-29 night):** the Codes page's Read runs PID 01 (MIL, monitors), then `80` sub 03 and
sub 05 for each listed module. Only those exact payloads are allowed (`InnovaProtocol.payloadAllowed`); sub 06
and the `64` session request stay refused. Module 01's codes (the PCM, OEM read) replace the old "codes not
readable" message. Modules that don't answer (~5.5 s each) are skipped for the rest of the session. The same three modules had the same records in the first capture, where the app also sent sub `06` to
exactly these modules. So `06` may not erase after all (or the codes came back). It stays forbidden anyway.

**Over Classic SPP (car, 2026-11-29 22:02):** long `DA 81` replies sometimes stop short (module 02's 266-byte
reply lost its last ~20 bytes). Waiting for the rest swallowed the next reply and shifted every later answer by
one module. Replaying the log: modules 02 and 1F each lost the tail of their reply for good (the rest never
came, even 9 s later); the other long replies arrived in two chunks a few ms apart. Present modules answer in
~2 s, "not fitted" (`02 00 00 00 11 00 00`) takes ~5.5 s. Fix: `InnovaParser.flushStalled` hands over a frame
that stalled for 300 ms (`InnovaFrame.truncated`; the driver checks every 250 ms while it waits, and again when
a new frame starts), and `moduleCodes` keeps a report that names another module as a late reply for that
module (`takeLateReports`) instead of filing it under the module being asked. Test: `ModuleScanReplayTest`.
That scan also showed the three stored codes from the afternoon (B11E8, U0256, U3003/U0401) gone.

## Service checks (`61`), oil reset (`8C`/`8D`/`8E`)

`61 <item> 04` reads one "service check" value. Replies: `DA 62 02 00 <u16>` (here always `00 00`, after a ~18 s
wait), or `DD 62 02 00 C2 05` within 0.2 s (not available). Screen times line up with these items:

| Screen (time) | Items sent | Result |
|---|---|---|
| Transmission fluid temp (17:52) | 19, 1D, 37, 2B | `DA 62 00 00` after ~18 s each |
| Battery voltage | `3C 02` | 0x375B = 14.17 V, 0x37B8 = 14.26 V (match the screenshots exactly) |
| **Tire pressure sensors** (17:53, again 17:55) | 2F 30 31 32, 4B 4C 4D 4E 4F, 5B 5E 5C 5D 5F 60, 8E 90 8F 91 (each sent twice) | all `C2 05`, so the app showed **N/A** |
| Odometer (17:54) | 03 | `DA 62 00 00` |

The tire items are four groups (probably the pressure locations for different Ford TPMS layouts). They were refused
instantly, which fits Ford TPMS sensors being asleep: they only transmit once the car has been driven for a minute
or so above about 20 mph. The car had just been started (RPM 0 at 17:40, idle from 17:50). A capture of this screen
right after a drive, with screenshots of the four pressures, is needed to tell which item is which wheel and the
scaling.

### Third capture (19:00-19:06, after a drive): tire pressures decoded

After a drive the same items answer. It is a two-step read:

1. `AD 61 02 <item> 04` → after 3-10 s `DA 62 02 00 <handle:u16 LE>`. Handle `00 00` = no such value.
   (`DD 62 02 00 C2 05` within 0.2 s = not available right now, e.g. tire sensors asleep before driving.)
2. `AD 62 02 <handle>` (the two handle bytes as received) → `DA 63 0A 00 <handle> <value:f64 LE>`.

| Item | Handle | Value | Meaning (screenshot) |
|---|---|---|---|
| `2F` | `E7 07` | 715.0 | front left tire: **1/20 psi** → 35.75 (shown 36) |
| `31` | `E6 07` | 765.0 | front right: 38.25 (shown 38) |
| `30` | `EA 07` | 695.0 | a rear: 34.75 (shown 35) |
| `32` | `E8 07` | 700.0 | the other rear: 35.00 (shown 35). Which rear is which isn't proven (both showed 35); the app assumes `30` = left rear |
| `4B` `4C` `4D` `4E` | `E7 87` `EA 87` `E6 87` `E8 87` | 2.0 each | per-tire status? (same handles with bit 15 set) |
| `2B` | `5B 04` | 1299.0 | **trans fluid temp, 1/16 °C** → 81.19 °C = 178.14 °F (shown 178.14 °F) |
| `4F` `5B`-`60` `8E`-`91` | `00 00` | — | not on this car |

These are plain reads (values only, no state change on the car), so MustangDash allow-lists exactly
`61 <2F|30|31|32|2B> 04` and `62 <2-byte handle>` (`InnovaProtocol.payloadAllowed`). Nothing else under 61/62.
The app reads them between stream windows every 5 minutes (2 while the sensors aren't reporting) or on Refresh.

`8C 04` → `09`, `8C 05` → `02`, `8C 07 01` → ASCII text: Ford's *manual* oil-life reset steps (setup button, hold
reset). Then `8D 01` → `02` and `8E 01 01` → empty. This is the app's **oil reset** procedure. On this car the reset is
done by hand on the dash, so the adapter probably didn't write anything, but `8C`/`8D`/`8E` must never be
allow-listed.

Other new ones: `4A 06 00` → VIN plus `21 00 0C 00 0F 00 23 00 …`; `80 … 64 … 00 01 …` → `DA 81` 512 bytes with the VIN
and the same numbers (session/vehicle setup); `45` can return `DD 46 C2 02` (read failed) after a bare `47`.

## Other commands, decoded 2026-11-29 night

| Cmd | Reply | Meaning |
|---|---|---|
| `01` | `DA 02`, 2491 bytes | **freeze frame (OBD mode 02)**: header with the PCM's CAN id `E8 07`, a value block (PID 00 bitmap `BF 9F A8 93` = this car's supported PIDs, PID 01 `00 07 E5 00`), then a table of `<flag AA/00> <pid> 02 <offset> 00 <len>` for every supported PID. Empty values because no code has stored a freeze frame |
| `3F` | `03 00 07 00 0A 00 00` | three u16 counts (3 / 7 / 10), sent right after `01`; not decoded |
| `4A 06 00` | `01 00 <VIN> 21 00 0C 00 0F 00 23 00 <u32 time> 01` | VIN plus four Innova vehicle-database ids 33 / 12 / 15 / 35 (likely year 1981+32 = 2013 / make / model / engine) and a Unix time 0x65A737BC = 2024-01-17 |
| `80 … 64 …` | `DA 81`, 512 bytes | `AA <VIN> 00 03 00` + the same four ids: the scan's session/vehicle setup |
| `E5` | 16 bytes, constant | adapter id |
| `E7` | `1C 03` | sent when the app disconnects; constant |
| `61 4B/4C/4D/4E 04` | value 2.0 each | one per tire (same handles as the pressures with bit 15 set): a per-sensor status; meaning unknown |
| `80` sub 05 header | `<x> <y>` = `10 3C`, `02 3C`, `FF 19`, `40 18` …; `<n>` = `26` / `1A` | per-module protocol details; not needed |

PID 01 from the car: `00 07 E5 00` = MIL off, 0 codes; misfire, fuel and comprehensive monitors supported and
complete; catalyst, EVAP, O2 sensor, O2 heater and EGR/VVT supported and complete.
The car also supports PIDs 03 (fuel system status: open/closed loop), 13 (O2 sensor locations), 1C (OBD standard),
32 (EVAP vapor pressure) and 41 (this drive cycle's monitors). MustangDash now streams 03 and 32.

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
