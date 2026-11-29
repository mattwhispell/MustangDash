# Mustang Dash

An OBD2 dashboard for a 2013 Mustang V6, built for the Dynavin 8 head unit (an Android head unit, used in landscape).

## Install on the Dynavin
1. Copy `MustangDash.apk` to a USB stick, plug it into the head unit, and open it with the file manager.
   (You may need to allow "Install unknown apps" for the file manager.)
2. Or, with USB debugging enabled on the unit: `adb install -r MustangDash.apk`
3. When asked, allow Bluetooth/Location. **Location must be ON** for BLE scanning on Android 9/10.

## Using it
- Plug the adapter in, turn the ignition ON, and open the app. It scans and connects to a device named `OBDII` automatically, and remembers it after that.
- **Dash**: tach with speed, plus the 9 most useful sensors your PCM reports (coolant, trans temp, IAT, voltage, mpg, vacuum…)
- **Data**: every sensor the car says it supports
- **Codes**: read stored and pending DTCs, check emissions readiness, and clear the check engine light
- **Trip**: distance, fuel used, average mpg, top speed, peak RPM, and 0-60 times
- **Terminal**: the raw adapter log. Send AT/OBD commands, or `hex:AA BB` to send raw bytes.

## About the HT500
The HT500 shows up as `CodeReader31C` over BLE and `OBDII` over Classic Bluetooth. Its BLE side answers ELM327
identification commands but **never answers actual car data requests**, so it can't be used for live data over BLE.
The Classic side hasn't been tested yet. See [HANDOFF.md](HANDOFF.md) for details. Any genuine ELM327 adapter
(BLE or Classic) works with the app.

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
./gradlew testDebugUnitTest  # protocol parser tests
```
