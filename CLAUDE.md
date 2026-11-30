# MustangDash

Android OBD2 dashboard app (Kotlin + Jetpack Compose) for a 2013 Ford Mustang V6 coupe, running on a
Dynavin 8 Android head unit. Plus PC-side Python tools for probing the Bluetooth OBD adapter.

**Read [HANDOFF.md](HANDOFF.md) first.** It has the current status, what was learned about the adapter
(it is NOT a real ELM327), and the open next steps.

## Build
- Android: `./gradlew assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`
- Tests: `./gradlew testDebugUnitTest`
- Needs `local.properties` with `sdk.dir=C:/Users/<you>/AppData/Local/Android/Sdk` (forward slashes!)
- JDK 17: Android Studio's `C:/Program Files/Android/Android Studio/jbr` works (`JAVA_HOME`); the system `java` may be 1.8
- JDK 17, AGP 8.11.0, Gradle 8.14.3, Kotlin 2.1.20, compileSdk 36, targetSdk 34, minSdk 24
- Python tools: `py -3.12` (has `bleak` 3.1.0 and `pyserial` installed). Python 3.8 is the default `python` and lacks them.

## Conventions
- Head unit is Android 8.1 (API 27, MT8227L) with NO BLE, so only Classic SPP reaches the adapter there. For BLE code use the deprecated APIs (`characteristic.value`, `writeDescriptor(d)`)
  and only override the deprecated `onCharacteristicChanged(gatt, char)`; overriding both double-delivers.
- `TimeoutCancellationException` is a `CancellationException`. Catch it *before* any generic
  `CancellationException` rethrow, or a timeout will silently kill the session coroutine.
- The probe tools and the app only send ELM327 text commands plus the read-only Innova commands in
  `InnovaProtocol.ALLOWED` (obd/Innova.kt, see docs/innova-protocol.md), and skip firmware-update (OTA/DFU)
  services. Keep it that way: only add an Innova command to the allow list once it is shown to be read-only
  (01, 3F, E5, E7 are still unknown and could clear codes or change settings). 61/62/80 are allowed only in
  their exact read forms (`InnovaProtocol.payloadAllowed`: tire pressures, trans temp, module list, module codes). Never allow
  8C/8D/8E (oil-life reset procedure) or 80 sub-command 06.
- Head unit: the `dynavinos` binder service (android.dynavin.IDynavinOsManager) owns the MCU/CAN-box link.
  Only call the listener register/unregister RPCs, plus RPC_SendInfo through `McuTap.sendClimate` only:
  message 0x50700 (E_ProtOS_Can_Air_Control), the codes in `McuTap.CLIMATE_CODES`, value 0/1 (user asked for
  climate control, 2026-11-29). Never any other RPC_SendInfo message, RPC_Command, RPC_Set*,
  RPC_HandleDnvKeyEvent etc. (they write to the MCU). Never open /dev/ttyMT* (the system reads it).
