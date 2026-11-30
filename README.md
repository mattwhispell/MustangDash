# Mustang Dash

An OBD2 dashboard for a 2013 Mustang V6, built for the Dynavin 8 head unit (an Android head unit, used in landscape).

## Install on the Dynavin
1. Copy `MustangDash.apk` to a USB stick, plug it into the head unit, and open it with the file manager.
   (You may need to allow "Install unknown apps" for the file manager.)
2. Or, with USB debugging enabled on the unit: `adb install -r MustangDash.apk`
3. When asked, allow Bluetooth/Location. **Location must be ON** for BLE scanning on Android 9/10.

## Using it
- Plug the adapter in, turn the ignition ON, and open the app. It scans and connects to a device named `OBDII` automatically, and remembers it after that.
- **Drive**: tach with speed, RPM, the estimated gear and a shift light (lamps, then a flashing bezel at the shift
  point set in Setup), plus six key values (coolant, trans temp, voltage, fuel with range to empty, mpg, intake air)
- **Performance**: G-meter (from the OBD speed and GPS heading, or an accelerometer if the device has one), peak g,
  estimated power and torque, and run timers (0-30, 0-60, rolling 5-60, 60-0, quarter mile with trap speed; best 0-60 and 5-60 are saved). While this page is
  open the adapter streams only RPM/speed/throttle/airflow, so speed updates about twice as often; "Stop fully to arm".
- **Engine**: every sensor the PCM reports, grouped (temperatures, fuel and trims, air and ignition, electrical, counters)
- **Trip**: This drive / Since fill-up / Trip A (saved across restarts; a fill-up is spotted from the fuel level),
  economy, range to empty, distance, fuel used, drive time, average and top speed, peak RPM, and the last 20 drives with their mpg.
  Enter the pumped amount at a fill-up to calibrate the airflow-based fuel estimate
- **Vehicle**: what the head unit's CAN box reports (climate, outside temperature, headlights, reverse, last button),
  GPS compass, altitude and speedometer error, and tire pressures (read every 5 min while stopped)
- **Codes**: check-engine status, emissions readiness, and trouble codes from every module (engine, ABS, airbags,
  body, climate, power steering…) through the HT500's module scan; clearing codes only with an ELM327 adapter
- **Climate**: A/C, recirculation, defrost, rear defrost, fan and temperature buttons on the Vehicle page, and a
  winter mode (Setup) that turns on max defrost, rear defrost and full heat when the car starts cold
- **CarPlay**: opens ZLINK5. With "Mini gauges" on (Setup), speed, RPM and coolant float on top of CarPlay.
- **Warnings**: a banner over the top bar on every page (plus a chime) for coolant or transmission too hot, not
  charging, voltage high, low tire, low fuel (with the range left), or the check-engine light; limits in Setup, tap to hide for 10 minutes.
  At night (headlights on) the whole dash dims.
- **Setup**: adapter scan/connect, units, mini gauges, warnings and shift light, winter mode. **Tools**: raw terminal,
  drive recorder (one CSV per drive, copied to the USB stick; tap one for a speed/rpm chart), CAN box recorder, head-unit probe and log export.

## About the HT500
The HT500 isn't a real ELM327. MustangDash talks to it with Innova's own protocol over Classic Bluetooth (`OBDII`):
live data, VIN, battery and check-engine status. See [docs/innova-protocol.md](docs/innova-protocol.md) and
[HANDOFF.md](HANDOFF.md). Any genuine ELM327 adapter (BLE or Classic) also works.

## PC tools
`tools/ble_probe.py` scans for BLE devices, dumps an adapter's GATT services, and sends ELM327 test commands:
```
py -3.12 -m pip install bleak
py -3.12 tools/ble_probe.py --scan
py -3.12 tools/ble_probe.py --address DC:0D:30:62:03:54
```

## Build
```
./gradlew assembleDebug      # -> app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest  # protocol, CAN box decoder and run-timer tests
```
