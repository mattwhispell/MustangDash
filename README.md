# Mustang Dash

An OBD2 dashboard for a 2013 Mustang V6, built for the Dynavin 8 head unit (an Android head unit, used in landscape).

## Install on the Dynavin
1. Copy `MustangDash.apk` to a USB stick, plug it into the head unit, and open it with the file manager.
   (You may need to allow "Install unknown apps" for the file manager.)
2. Or, with USB debugging enabled on the unit: `adb install -r MustangDash.apk`
3. When asked, allow Bluetooth/Location. **Location must be ON** for BLE scanning on Android 9/10.

## Using it
- Plug the adapter in, turn the ignition ON, and open the app. It scans and connects to a device named `OBDII` automatically, and remembers it after that.
- **Drive**: tach with speed, RPM and the estimated gear, plus six key values (coolant, trans temp, voltage, fuel, mpg, intake air)
- **Performance**: G-meter (from the OBD speed and GPS heading, or an accelerometer if the device has one), peak g,
  estimated power and torque, and run timers (0-30, 0-60, 60-0, quarter mile with trap speed)
- **Engine**: every sensor the PCM reports, grouped (temperatures, fuel and trims, air and ignition, electrical, counters)
- **Trip**: average and instant economy, distance, fuel used, trip time, average and top speed, peak RPM
- **Vehicle**: what the head unit's CAN box reports (climate, outside temperature, headlights, reverse, last button),
  GPS compass, altitude and speedometer error, and the tire-pressure panel (values still to come)
- **Codes**: check-engine status, emissions readiness, and trouble codes from every module (engine, ABS, airbags,
  body, climate, power steering…) through the HT500's module scan; clearing codes only with an ELM327 adapter
- **Climate**: A/C, recirculation, defrost, rear defrost, fan and temperature buttons on the Vehicle page, and a
  winter mode (Setup) that turns on max defrost, rear defrost and full heat when the car starts cold
- **CarPlay**: opens ZLINK5. With "Mini gauges" on (Setup), speed, RPM and coolant float on top of CarPlay.
- **Setup**: adapter scan/connect, units, mini gauges. **Tools**: raw terminal, CAN box recorder, head-unit probe and log export.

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
