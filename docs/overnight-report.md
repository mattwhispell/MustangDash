# Overnight report (2026-11-29 → 30)

Branch: `overnight-2026-11-30` (pushed; nothing merged into `main`). APK: `E:\app-debug.apk` (debug build of
the branch). Every commit builds and passes all unit tests. Details per step: [overnight-log.md](overnight-log.md).
This report is updated through the day (you asked for work to continue past 3:40 AM); newest state on top.

## Status as of 03:00 (session 5)

- **Coolant updates every ~30 s instead of every ~3 min.** Your logs showed the coolant reading arriving only every
  2½-3 minutes (it was one of ~30 "slow" readings taking turns), and with the Performance page open it could be
  13+ minutes old, so the "Engine hot" warning could miss it. Now coolant and battery voltage take turns in one slot
  of every 15 s window; the other slow readings (intake air, fuel level, etc.) come round every ~4 min instead of ~3.
  The list is the same length, so RPM and speed update as fast as before. **Untested on the car.**
- **Shorter freeze on the highway:** the tire/trans read pauses the live data. At a stop that's fine, but once
  it's 10 min overdue it runs while driving, and your logs show it taking 16-31 s (the gauges freeze that long).
  While moving it now reads only the trans temp and the check-engine light (~3-12 s); the tires wait for the next
  stop. **Untested on the car.**
- **"Transmission hot" no longer goes blind on long drives:** trans temp only comes from that read (up to ~15 min
  apart while moving), but the warnings ignored anything over 6 min old. While the engine runs, trans temp now
  counts for 16 min; fuel level for the fuel-low warning for 30 min.
- **Nothing lost at power-off:** when the head unit announces it's shutting down, the app now saves the trip
  totals and writes out the last rows of the drive recording *before* it copies the logs to the USB stick. Before,
  the trip file was saved every 30 s and the drive file every 5 s, so the end of each drive could go missing.
  Checked on the emulator by sending the same shutdown signal: logged, trip file rewritten, no crash.
- **Trip page:** the first tab says "Last drive" (instead of "This drive") when the saved drive ended more than
  10 minutes ago, which is what you'll see right after starting the car until new data arrives.
- New test for the OBD formulas (rpm, speed, temps, fuel trims, voltage, cold-weather trans temp below freezing,
  short replies) and the trouble-code names: all were already right, nothing changed. 73 tests pass.
- Setup's warning settings checked on the small 800x480 screen: they fit.
- Still no new car logs on the USB stick (newest 22:13 last night), so the climate decode is still waiting.

## Status as of 02:50 (session 4)

- **Range on the Drive page:** the fuel tile's label now reads e.g. "FUEL · 339 MI" (the same number as the Trip
  page's Range card). It says plain "Fuel level" until there's enough driving to know your mpg. Fits at 1024x600
  and 800x480.
- **"Fuel low" warning:** when the fuel level drops under 10% of the tank, the banner shows "Fuel low · 8% of the
  tank · about 30 mi left" with a short (non-critical) chime. Change or switch it off in Setup → Warnings → "Fuel
  below (% of tank)" (0-25%, steps of 5; 0 = off). Not seen on screen yet (the demo tank is 88% full); covered by a test.
- New test that the saved best 0-60 survives a restart, isn't replaced by a slower run, and is cleared by the
  second Reset tap. 67 tests pass.
- **More accurate 0-60 start:** the car reports speed only every ~0.76 s, so the app guessed the launch moment as
  halfway between the last "stopped" and the first "moving" reading, which could be off by up to 0.38 s. On a real
  launch (first reading 3+ km/h) it now works the start out from the first two moving readings. Gentle pull-aways
  (1-2 km/h first reading, like all nine in your logs) keep the old guess, since whole-km/h readings that low are too
  coarse. Also fixed a small quarter-mile error (the first half-second's distance was counted twice).
- **Gear display while braking:** slowing toward a stop it kept showing the last gear (e.g. "5" at 12 mph) for
  1.5 s; now it shows "–" as soon as the numbers stop fitting that gear. Checked against all four of your drives:
  the 1-2-3-4-5-6 on the 20:54 pull is unchanged. (5th at ~30 mph and 850 rpm on a coast-down is real, not a bug.)
- Re-checked session 3's stream-loop tidy-up line by line against the old code: same behaviour.
- Still no new car logs on the USB stick (newest 22:13), so the climate decode is still waiting.

## Status as of 01:25 (session 3)

- **Range to empty** on the Trip page (new card next to Instant): fuel level × the 16-gallon tank ÷ your car's own
  economy (the fill-up trip once it's 25+ miles, otherwise your recent drives together). It uses the calibrated
  fuel estimate, so entering gallons at a fill-up also makes the range better. The bar under it turns red below 12%.
  Shows "--" until there's enough driving to know your mpg. Fits at 1024x600 and 800x480 (demo: 339 mi).
- **Best 0-60 and best 5-60 are now kept.** The head unit force-stops the app at every power-off, so the bests
  used to vanish after each drive. They're saved now, and every finished run (0-60, 5-60, 60-0, quarter mile) is
  written to the session log as a "Run: ..." line. Performance → *Reset* clears the peak g's as before; tap it a
  second time (it says "Clear bests too?") to also clear the saved bests.
- Code tidy-up, no behaviour change: the rules for when the adapter swaps PID lists, how long each window lasts and
  when the tire/trans read may run are now in one small, unit-tested file (StreamPlan) instead of inside the
  connection loop. 62 tests pass.
- Re-read the drive recorder, USB copy and winter-mode code: no bugs. One limit to know about: the front-defrost
  button is a toggle and its on/off state isn't decoded yet (no recording with climate presses so far), so if
  defrost is already on when winter mode runs, winter mode would turn it **off**. Rear defrost is checked first.
- No new car logs on the USB stick since 22:13, so the climate decode is still waiting for a recording.

## Status as of 00:17 (session 2)

- **Rolling 5-60 mph timer** on the Performance page (most of your launches are rolling, so 0-60 never fired).
  It arms whenever you're under 5 mph without a full stop ("Armed: rolling 5-60"), times from the moment speed
  passes 5 mph until 60, and shows the time live. Lifting off (speed drops 5 mph below its best) or a data gap over
  2 s cancels it. The Runs card now shows 0-30 | 5-60 roll, 0-60, Best 0-60 | Best 5-60, 60-0, ¼ mile; it fits at
  1024x600 and 800x480. During a run the adapter's list isn't swapped, so no 1.2 s gap cuts it.
  Replaying all four of your driving logs gives no 5-60: the one hard pull (20:54) had a 3 s gap at the start.
- **Fixed a gap in Performance focus** (from earlier tonight): with the Performance page open, the short RPM/speed
  list ran forever, so coolant, trans temp and voltage froze and their warnings (and the tire/check-engine reads)
  couldn't fire. Now it streams the short list for 60 s, then one normal 15 s window, and repeats. It never swaps
  during a run, nor while you're stopped/creeping and armed (for up to 3 extra minutes), and it skips the 15 s
  tire read at stops while the page is open (unless it's 10 min overdue).
- **Fuel economy calibration:** the mpg numbers are an estimate from airflow. Trip → Since fill-up → *Filled up…*
  now asks (optionally) how many gallons you pumped. If you filled to the click, the app compares that with its
  estimate for the tank you just refilled and corrects all future fuel/mpg numbers (averaged over up to 5 tanks;
  ignored for tanks under 25 miles or more than 40% off). The footnote under Recent drives shows the factor. This
  also works after the app spotted the fill-up by itself: enter the gallons within the first ~12 miles.
- **Drive chart:** in Tools → Drives, tap a drive to see its speed (red) and rpm over the whole drive, plus
  duration, distance, top speed, peak rpm and max coolant. Tap Close (or the drive again) to go back. Checked on
  the emulator with your 20:37 drive rebuilt from the log: the 20:54 pull shows as a spike to 81 mph / 6,317 rpm.
- **Fixed a false "Not charging" alarm:** after the engine stops with the head unit still on, the app kept the last
  RPM, thought the engine was running, and the resting battery (~12.2 V) would have raised a critical warning and
  chime. Now RPM must be under 10 s old to count, and any reading older than 6 minutes is ignored by the warnings.
- With the engine off (no live data for 8 s) the RPM/speed/throttle gauges now show "--" instead of freezing on
  the last value. Temperatures and fuel level keep their last reading.
- 0-60 timing now ends when you lift (like the 5-60), instead of staying "running" 40 s after every pull-away.
- The "Clear codes" confirmation was cut off on the 1024x600 screen (the "engine OFF, ignition ON" line didn't
  show). Shortened, with that line first.
- Re-read session 1's cold-boot and connect changes: no problems found. Scanned all 11 car logs for errors:
  nothing new (the many connect failures were all while the head unit's Bluetooth was off, already handled).
- Removed the dead "repeated RPM/speed" code (no behaviour change).
- Checked Trip and Tools → Drives at 800x480: both fit.

## Status as of 23:15 (first checkpoint)

### Fixed from your car logs
- **G-meter was dead on the car.** The adapter sends speed only about once every 0.76 s, and the G-meter needed
  4 speed readings within 1.5 s, so it never showed anything (0.08 g at most over all four drives). Now it works
  with the real rate. Replaying your drives: 0.41 g on the 20:54 full-throttle pull (4 → 131 km/h), 0.15-0.29 g in
  normal driving.
- **"Repeated RPM/speed" stream mode did nothing.** The HT500 drops duplicate PIDs from a list: RPM, speed,
  throttle, load and airflow all came exactly equally often. Removed it. Instead, while the **Performance** page is
  open the adapter streams only RPM/speed/throttle/airflow with no list swaps, which should roughly double the
  speed update rate and stop a list swap from cutting a launch. (Your 20:54 pull wasn't timed: it was a rolling
  start, right after a 3-second gap from a list swap.)
- **Module scan answers were shifted by one module** (22:02): modules 02 and 1F never sent the end of their long
  reply, and every later answer got filed under the wrong module. The app now uses a reply whose end never comes,
  and files a late reply under the module it names.
- **The app tried to connect to a phone** at 22:04. Most likely a tap on the Setup device list just as it re-sorted
  by signal strength. The list no longer re-sorts, every connect logs why it started, and two connect attempts
  can't run at once anymore (two did at 22:07).

### New
- **Warnings banner** on every page, replacing the top bar while active (amber, or blinking red for critical),
  plus a chime: coolant over 235 °F, trans over 240 °F, under 12.4 V with the engine running, over 15.2 V, tire
  under 28 psi, check-engine light on. All limits are in Setup → "Warnings and shift light". Tap the banner to hide
  it for 10 min. The check-engine status is now re-read every 5 minutes, so a new light shows without a code read.
- **Shift light** on the Drive tach: five lamps across the top of the dial over the last 800 rpm, then lamps and
  bezel flash at the shift point (default 6,000 rpm, set in Setup).
- **Night dim**: with the headlights on (from the CAN box) the whole dash dims. Can be turned off in Setup.
- **Trip page**: tabs for *This drive*, *Since fill-up* and *Trip A*, all saved across restarts. A new drive starts
  after 10 minutes without data. A fill-up is detected when the fuel level jumps 15% or more while stopped (or tap
  "Filled up"). The right side lists your last 20 drives with mpg.
- **Drive recorder** (Tools → Drives): one CSV per drive, 4 rows a second (speed, rpm, throttle, load, airflow,
  coolant, trans, volts, gear, g, fuel rate; no GPS position). It lands in the logs folder and gets copied to the
  USB stick with the logs. On by default.
- **Performance page**: shows "Stop fully to arm" / "Armed: timing the next launch" under the run times.

### Couldn't do
- **Climate status decoding (backlog 1):** the CAN box recording from 22:00 (with your front-defrost, fan and
  recirc presses) was never written. **Cause found and fixed:** the app started at 22:00:07, at a cold boot, before
  the head unit's storage was ready. The recording file and the session log both failed to open, silently (the log
  lost its first 6 s, and the recording counted 1,171 messages but saved none). Now both keep lines in memory and
  retry every 3 s, and the CAN box listener also retries if the `dynavinos` service isn't up yet. Next time you're
  in the car, press a few climate buttons (debug builds record the CAN box automatically), and the recording will
  be on the stick.

## Try in the car
1. Drive page: the shift light lights at 5,200-6,000 rpm (or set a lower shift point in Setup to see it safely).
2. Performance page open, stopped: does it say "Armed"? Pull away: does it time 0-30/0-60? Do the g numbers look
   believable (about 0.2-0.4 g in normal driving)? The log should say "Performance focus: streaming
   RPM/speed/throttle/MAF only". **Untested:** whether the adapter really speeds up with a 4-PID list.
3. Codes → Read: does the module scan list modules with sensible names, and no "late reply" mix-ups?
4. Trip page after two drives: does *This drive* reset after the car sat 10+ minutes, and does *Recent drives*
   show the earlier one?
5. Turn the headlights on: the dash should dim.
6. Performance page, creep under 5 mph (it should say "Armed: rolling 5-60"), then accelerate to 60 where it's
   safe and legal: a 5-60 time should appear.
7. After a drive: Tools → Drives → tap the drive. Does the chart look like the drive you just did?
8. Next fill-up: fill to the click, then Trip → Since fill-up → *Filled up…* and enter the gallons from the pump.
9. Pull the USB stick: there should be a `drives/` folder with a CSV per drive.
10. Trip page: after a 25+ mile tank (or a few drives), Range should show a number; does it roughly match the car's
    own distance-to-empty?
11. Do a timed run, switch the head unit off and on: Best 0-60 / 5-60 should still be there.
12. Let the tank run under 10% (or set Setup → Fuel below to 25% when you're near a quarter tank): a "Fuel low"
    banner with the miles left should show, and the Drive page fuel tile should show the range.
13. With front defrost already on, start the car with winter mode on: does it switch defrost off? (see above)
14. Look at the session log after a drive: "Stream window" lines (logged for the first few) should alternate 05 and
    42 in their lists at about the same values/s as before (~10/s); on a long highway stretch there should be a
    "Trans check while moving" line with a short time.
15. Turn the car off at the end of a drive, then check the USB stick: the newest `drives/` CSV should run right up
    to the moment you switched off, and the session log should end with "Head unit powering down".

## Needs your decision
- HT500 command `01` is decoded as the freeze-frame read (RepairSolutions2 sends it), which would let the Codes
  page show the conditions when a code set. CLAUDE.md still lists `01` as unknown, so it stays off the allow list
  until you say it's OK to add it.
- Tank size for the range is 16.0 gal (2013 V6). Range is only as good as the PCM's fuel-level reading near empty.
- Warning limits are my guesses for the 3.7/6R80 (235 °F coolant, 240 °F trans, 12.4 V / 15.2 V, 28 psi). Change
  them in Setup if you want. If you'd rather have them blank or off by default, say so.
- An oil-change reminder would need the odometer; the HT500 returns no value for it (service item 03), so the app
  could only count miles it was connected for. Say if you want that anyway (you'd enter the mileage at each change).
- The drive recorder is on by default (~1 MB per hour). Turn it off in Tools → Drives if you don't want it.
- Fuel calibration only learns from tanks you enter gallons for. If you'd like it to also use the fuel-level
  gauge on its own (less accurate), say so.
