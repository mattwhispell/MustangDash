# One-shot capture checklist (car + iPhone)

Goal: in one session, record everything needed to (1) put a meaning on every head-unit CAN-box message and
(2) find the HT500 requests behind RepairSolutions2's tire pressures and other screens. About 30-40 minutes.

## Before you go to the car
- Install the newest `app-debug.apk` on the Dynavin.
- iPhone: install Apple's **Bluetooth logging profile** the same day (it expires after a few days):
  developer.apple.com/bug-reporting/profiles-and-logs → Bluetooth (iOS), then Settings → install it.
- Keep CarPlay **off** for parts A and B (don't plug in; turn off Wi-Fi on the phone if it starts wireless CarPlay).
  Part A's last steps test wired CarPlay on purpose.

## Part A: head unit (MustangDash), about 15 minutes
1. Start the engine. Wait for MustangDash's status bar to show `HT500 (Innova …)` and live numbers.
2. Probe tab → **Listen to CAN box**. A step card appears.
3. Do each step on the card, then tap **Done → next**. Take your time; a pause between actions helps.
   Use **Mark** if something interesting happens that isn't on the list (a warning chime, a message on the dash).
   The steps: baseline, headlights, high beams, dash dimmer, turn signals, hazards, each door, trunk, full-lock
   steering, every steering-wheel button, brake, handbrake, reverse, climate (fan, temperature, A/C, recirc),
   seatbelt, wipers, a short drive, wired CarPlay on/off, then engine off with the key at ON.
4. Tap **Stop CAN box listener**.

## Part B: iPhone + RepairSolutions2, about 10-15 minutes (engine running)
1. On the Dynavin: Connect tab → **Disconnect** (so the adapter only talks to the phone).
2. In RepairSolutions2, **take a screenshot of every screen you open**. The screenshot times line up with the
   Bluetooth log, and the numbers on them are what I match the bytes against.
3. Live data for about a minute (RPM, speed, coolant are enough).
4. Run a **full scan** (all modules) and let it finish.
5. Open the **tire pressure** screen. Screenshot it.
6. Open each module that has codes, and any freeze-frame / details screen. Screenshot each.
7. Any other **read-only** screens you can find: battery / charging test, vehicle info, emissions readiness,
   maintenance or recall info. Screenshot each.
8. **Do not tap** anything that says erase, clear, reset, relearn, calibrate, program, or service-reset.
9. Close RepairSolutions2, then save the diagnostic bundle: both volume buttons + side button for about a second.
   Wait about 10 minutes before copying it off the phone.

## Part C: collect
- Dynavin: Probe tab → **Package logs**. Copy `/sdcard/MustangDash/export/MustangDash_<time>.zip` to the USB stick
  (it includes the `mcu_<time>.txt` listener file and the session log).
- iPhone: the `sysdiagnose_…tar.gz` (check the download finished) and all the RepairSolutions2 screenshots.

## What each part answers
| Data | Tells us |
|---|---|
| `mcu_<time>.txt` with step markers | which head-unit message (if any) each light, door, button, gear and climate action produces, and its byte layout |
| session log | OBD values at the same moments (speed, RPM, coolant, ambient) to check scalings; Bluetooth on/off around wired CarPlay |
| iPhone Bluetooth log + screenshots | the exact HT500 requests for the full scan, tire pressures and the other screens, with known values to decode them |

## Tire pressures (done 2026-11-29, see docs/innova-protocol.md)
The first 2026-11-29 capture got **N/A**: the adapter refused every tire item instantly. Ford tire sensors only transmit
after the car has been driven, so:
1. Drive at least 5 minutes, some of it above 25 mph. Park, leave the engine running.
2. Same day as the Bluetooth logging profile install. MustangDash: **Disconnect**.
3. RepairSolutions2 → Service Checks → **Tire Pressure** only. Screenshot the result (the four PSI values).
4. Save the diagnostic bundle (both volume buttons + side button) and send it with the screenshot.

## Optional extras
- A **raw CAN monitor** adapter (for example a genuine OBDLink, which can watch all traffic) would expose what the
  OBD port broadcasts on the 500k bus: wheel speeds, steering angle, brake pressure, yaw rate, g-forces, gear
  (Racelogic lists these for the S197). The HT500 can't do this; it only answers its own requests.
