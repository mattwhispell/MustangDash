# Overnight work brief (night of 2026-11-29 → 2026-11-30)

You are working alone on MustangDash while the owner sleeps. They asked for non-stop work on the app from
10:45 PM through the night and the next day (originally until 3:45 AM; extended at ~23:00), "researching, looking through logs, decoding, feature planning,
implementing, preparing for me to look over in the morning". They gave blanket permission for normal
development work. Several sessions may be started (10:45, then hourly pick-ups); they share one log and one
lock so only one works at a time.

## 0. Start-up (every session)

1. Repo: `C:\Users\river\source\repos\MustangDash`. Read `CLAUDE.md`, then `HANDOFF.md`, then this file, then
   `docs/overnight-log.md` (create it if missing) to see what earlier sessions did.
2. **Lock:** `docs/overnight-lock.txt` holds an ISO time. If it exists and is less than 20 minutes old, another
   session is working: append one line to `docs/overnight-log.md` ("<time> pick-up exited: session active") and
   stop. Otherwise write the current time into it, and refresh it at least every 15 minutes while you work.
   Delete it when you finish.
3. **No stop time (owner, 2026-11-29 ~23:00: "keep going thru the morning and day too, keep those limits empty").**
   Keep working through the night, morning and day of 2026-11-30; hourly pick-ups run until 11:45 PM. There is no
   03:40 cut-off any more. Instead, do a **rolling wrap-up** (section 5) before each session ends and at least every
   ~2 hours, so the report, the pushed branch and `E:pp-debug.apk` are always current when the owner looks.
4. Git: work on branch `overnight-2026-11-30` (create it from `main` if it doesn't exist; if it exists, check it
   out). The first session commits the existing uncommitted work there first ("Climate control, winter mode,
   USB auto-copy, module-scan fix"). Commit after every finished piece with a clear message ending in
   `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. You may `git push -u origin overnight-2026-11-30`.
   **Never** push to `main`, never force-push, never rewrite history, never merge into `main`.

## 1. Hard rules (from CLAUDE.md; they override everything)

- Never add anything to the Innova allow list beyond `InnovaProtocol.ALLOWED` + `payloadAllowed` as they are.
  Never send `80` sub 06, `8C/8D/8E`. Never add MCU writes beyond `McuTap.sendClimate` (0x50700, listed codes,
  value 0/1). Never open /dev/ttyMT*.
- Keep the VIN and personal data (names, phone MACs, emails) out of committed files.
- The car and head unit are NOT connected tonight. Don't try to reach them. The USB stick may be at `E:`:
  read it freely; the only thing you may write there is the final `E:\app-debug.apk` (section 5). Never delete
  or modify anything else on `E:`.
- Don't download or install software, APKs or packages from the internet. Web research (reading pages) is fine.
- Don't touch other repos, system settings, or anything outside this repo except the emulator and `E:\app-debug.apk`.

## 2. Tools on this PC

- Build: `export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"; ./gradlew assembleDebug testDebugUnitTest -q`
  (Git Bash, repo root). APK: `app/build/outputs/apk/debug/app-debug.apk`. All unit tests must pass before a commit.
- Python: `/c/Users/river/AppData/Local/Microsoft/WindowsApps/python3.13.exe -I` (no bleak/pyserial).
- Android SDK: `C:/Users/river/AppData/Local/Android/Sdk` (adb in `platform-tools`, dexdump/aapt in `build-tools/35.0.0`).
- Emulator: `emulator -avd Pixel_3a_API_34_extension_level_7_x86_64 -no-snapshot-save -no-audio -no-boot-anim -gpu swiftshader_indirect`
  (run in the background). Then `adb shell wm size 1024x600; adb shell wm density 320` (the head unit's screen).
  Demo data: `adb shell am start -n com.mustangdash.obd/.MainActivity --ez demo true`. Screenshot with
  `adb exec-out screencap -p > file.png` and look at it. Rail items sit at x=40, y≈25/85/145/205/265/325/385/445/505
  (Drive, Perf, Engine, Trip, Vehicle, Codes, CarPlay, Setup, Tools). Also check 800x480 at density 160.
  Wrap adb calls in `timeout 15` (some `adb emu` commands hang). Put scratch files in your scratchpad, not the repo.
- Car logs (if `E:` is present): `E:\Android\data\com.mustangdash.obd\files\MustangDash\` (logs/session_*.txt,
  mcu_*.txt CAN box recordings, probe_*/). Older ones: `E:\logs`, `E:\mcu_*.txt`. Head-unit clock is 1 h ahead of EST.
- Dynavin code dumps (if still there): `C:\Users\river\AppData\Local\Temp\claude\c764fcf8320e1c5d\8d14ec7b-ba5b-44a2-9480-8f813186ff36\scratchpad`
  (`dex_out/*.dex`, `tmp_*.dex.txt`, `bootfw_dump.txt`). `tools/dex_field_order.py` recovers struct field order.

## 3. Backlog (work top-down; skip what's blocked; add your own ideas)

Decoding (from the logs on `E:` and the docs):
1. Any `mcu_*.txt` recording newer than 21:00 head-unit time: line up `### MARK SENT climate` lines with the
   `0x58500` climate status that follows. Pin down: front-defrost bit, A/C max, air-direction bits in bytes 0-2/4-5,
   the LO set-temperature code (HI = 4090), climate on/off. Update `McuDecode`/`Climate`, the Vehicle page
   toggles (Defrost should light up from real state), tests, and `docs/dynavin-mcu-protocol.md`.
2. Check the gear estimate (`obd/Gear.kt`) and G-meter/run timers (`motion/Motion.kt`) against every session log
   with driving (RX `DA 46 … 0C`/`0D` frames): replay them in a JVM unit test or a Python script, look for
   wrong gears, impossible g, missed 0-60s. Tune and add regression tests from real data (no VIN in fixtures).
3. Look for anything else undecoded in the logs (unknown key codes, Innova replies, `3F`, tire status 4B-4E).

App work (keep the dark red/black style; every page must fit 1024x600@320 with no clipping):
4. Warnings: coolant/trans too hot, voltage low/high, tire low (from `ObdManager.tires`), check-engine on, a
   visible banner on every page plus an optional chime; thresholds in Setup.
5. Shift light on the Drive tach (configurable RPM), and a night/dim look when the CAN box says headlights are on.
6. Trip history that survives app restarts (SharedPreferences or a small JSON file), with "since fill-up" and
   "this drive"; fuel economy per drive.
7. Drive recorder: optional CSV of speed/RPM/throttle/coolant/g per drive in the logs folder (it gets mirrored
   to USB automatically), with a Tools page to see recent drives.
8. Performance page: show which g source is active, a live 0-60 readiness hint ("stop fully to arm").
9. Code health: small, safe refactors only where they make the above easier; keep `ObdManager` behaviour the same.
   More unit tests (parsers, decoders, timers, gear).
10. Docs: README feature list, HANDOFF "Pick up here", protocol docs.

Ideas you think of are welcome, as long as they're in scope (this app, its docs, its tools) and within section 1.

## 4. Working style

- Small steps: implement → build → unit tests → emulator screenshots for UI changes → commit → log.
- After each finished item, append to `docs/overnight-log.md`: time, what changed, files, how verified,
  anything uncertain. Keep entries short.
- If something fails twice, note it in the log and move on to the next item.
- Never leave the build broken on the branch: if you can't finish something, revert it before committing.

## 5. Wrap-up (rolling: before each session ends, and every ~2 hours)

1. Make sure the branch builds and all tests pass; commit; push the branch.
2. Copy the final debug APK to `E:\app-debug.apk` if `E:` is present (only that file).
3. Write or update `docs/overnight-report.md` for the owner (keep one report, newest state first): what's new (with screenshots described in words, not files),
   what was decoded, what's untested on the car, what to try in the car tomorrow (a short checklist), and
   anything that needs their decision. Plain words, short. Commit and push it.
4. When the session ends: delete `docs/overnight-lock.txt` and add a line to `docs/overnight-log.md`.
