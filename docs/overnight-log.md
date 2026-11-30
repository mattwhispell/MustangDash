# Overnight log (2026-11-29 → 30)

- 22:46 Session 1 start. Branch overnight-2026-11-30 created from main; committed the existing uncommitted
  work ("Climate control, winter mode, USB auto-copy, module-scan fix"). Build + tests green. Lock file gitignored.
- 22:51 Backlog 1 (climate decode): BLOCKED. The only mcu_*.txt after 21:00 on E: is 21:00:33 (no climate). The 22:00
  session's recording (1171 msgs, 48× 0x58500, with front-defrost/fan/recirc sends at 22:02-22:03) never reached the stick.
- 22:51 Module scan fix (from the 22:00 log): modules 02/1F lost their reply tails, shifting all later answers.
  Innova.kt: InnovaParser.flushStalled + 250 ms poll in request(); moduleCodes keeps late reports (takeLateReports),
  ObdManager merges them. New ModuleScanReplayTest (2). docs/innova-protocol.md updated. Tests green.
- 22:57 Connect fixes (from the 22:04/22:07 log): device list no longer re-sorts by RSSI (a tap hit a phone),
  each connect logs its cause, a new connect waits for the old loop and aborts its pending SPP socket. Built, tests green.
- 22:57 Backlog 2 (replay): tools/log_extract.py + DriveReplayTest (runs with MUSTANGDASH_REPLAY_DIR). Found:
  G-meter was dead on the car (speed only every ~0.76 s; fit needed 4 pts/1.5 s). Fixed fit; replay peak 0.41 g on the
  20:54 WOT pull (4→131 km/h), 0.15-0.29 g normal driving. MotionRealDriveTest pins it. Gear estimate looks physically
  right (5th at ~48 km/h/850 rpm is real lugging; 1st to 68 km/h at 6100 rpm on the WOT pull). No 0-60 in the logs: the
  only hard pull was a rolling start right after a 3 s list-swap gap.
- 22:57 Found: the HT500 drops duplicate PIDs in a stream list (all fast PIDs ~1097 values each), so "repeated
  RPM/speed" did nothing. Removed that mode. New Performance focus (Performance page open → list 0C 0D 11 10, no swaps,
  no tire reads) + "Stop fully to arm / Armed" hint (backlog 8). Emulator 1024x600 checked. Untested on the car.
- 23:01 Backlog 3: nothing new to decode (all MCU ids and Innova frames in the logs already explained). Backlog 4 done: warnings banner/chime/Setup card (+ shift-light and night-dim settings for item 5), MIL re-read every 5 min. Emulator checked (banner, Setup card). Owner (live, ~23:05): keep going through the morning and day, no stop time.
- 23:10 Backlog 5 done: shift light (lamps + flashing bezel) and night dim; Performance footnote shortened (was clipped at 800x480). Emulator both sizes.
- 23:12 Backlog 6 done: TripLog (drive / fill-up / trip A / last 20 drives, saved), new Trip page with tabs + Recent drives. TripBookTest. Emulator 1024x600 checked.
- 23:14 Backlog 7 done: DriveRecorder (drives/drive_<time>.csv, 4 Hz, default on) + Tools → Drives tab. Test + emulator screenshot.
- 23:14 Rolling wrap-up #1: report, README, HANDOFF; build+tests green; APK copied to E:\app-debug.apk; pushed.
- 23:16 Root cause of the missing 22:00 recording: cold-boot storage not ready → LogStore + McuTap file opens failed silently. Both now buffer+retry; McuTap retries dynavinos for 2 min. App launches clean on emulator.
- 23:17 GearRealDriveTest: the 20:54 pull reads 1→2→3→4→5→6 (1st to 68 km/h @6100, 2nd to 127 km/h @6300).
- 23:17 Rolling wrap-up #2 and end of session 1: build + 48 tests green, APK copied to E:\app-debug.apk, pushed, lock released.
  Ideas for the next session (in order):
  1. Emulator check of Trip and Tools → Drives at 800x480/160 (only 1024x600 checked so far).
  2. Remove the now-dead repeat-PID code (StreamMode.repeatFast, InnovaProtocol.interleaveFast + its test) once
     nothing else needs it; keep behaviour the same.
  3. Vehicle page: light the Defrost/Rear defrost toggles from real climate state; blocked until a climate recording
     exists (the cold-boot fix should produce one on the next drive).
  4. Performance: a 5-60 mph rolling-start timer (most launches in the logs are rolling).
  5. Code health: split ObdManager's Innova stream loop into its own file (no behaviour change), more tests.
  6. Keep docs/overnight-report.md current (newest on top) at each wrap-up.
- 23:46 Session 2 (pick-up 23:45) start. Lock taken.
- 23:56 Removed dead repeat-PID code (StreamMode.repeatFast, InnovaProtocol.interleaveFast; its test now just checks pidList encoding). No behaviour change.
- 23:58 Rolling 5-60 mph timer (Motion.rolling: armed under 5 mph, timed from the 5 mph crossing to 60, cancelled by a 5 mph lift, a >2 s data gap or >30 s). Performance → Runs shows 0-30 | 5-60 roll and Best 0-60 | Best 5-60. Tests: synthetic 5.5 s run, lift cancels, the real 20:54 pull (3 s gap) gives none. Emulator 1024x600 and 800x480 fit.
- 23:59 800x480/160 checked: Performance, Trip, Tools → Drives all fit (session 1's idea 1 done).
- 23:59 Replayed all 4 driving logs through the new timer: no 5-60 anywhere (the only hard pull has a 3 s gap), as expected.
- 00:00 Rolling run keeps the stream list steady (Motion.runActive includes it), live "5-60 · x s" text, and an
  "Armed: rolling 5-60" hint while creeping under 5 mph. Tests extended; build + tests green.
- 00:02 Rolling wrap-up #3: report/README/HANDOFF updated, build + tests green, pushed, APK to E:.
- 00:03 Reviewed session 1's cold-boot (LogStore/McuTap buffering) and connect-loop changes: no bugs found.
  Found: Performance focus never ended its stream window, so coolant/trans/volts froze (warnings blind) and service
  reads never ran while the page was open. ObdManager: focus alternates 60 s short list / 15 s normal window; holds
  during runs and while armed (≤3 min extra, Motion.launchArmed); no stop-time tire reads while focused unless 10 min
  overdue. Build + tests green. Untested on the car (needs the adapter).
- 00:03 0-60/¼-mile run now ends on a lift (5 mph below its peak) like the rolling run; it used to stay
  "running" (holding the stream list, skipping tire reads) up to 40 s after every ordinary pull-away. Test added. Green.
- 00:04 Warnings false alarm fixed: values are never cleared, so with the engine off (head unit still on) the
  last RPM kept "running" true and a resting ~12.2 V battery would raise a critical "Not charging" + chime.
  ObdManager.valueAgeMs (per-key arrival time); WarningRules ignores RPM older than 10 s and other values older than
  6 min. WarningsTest.staleRpmIsNotRunning. Green.
- 00:05 Fill-up detector vs real fuel level (PID 2F): biggest jump between readings 1.6%, so the 15% threshold is safe.
- 00:08 Drive chart: tap a drive in Tools → Drives to see speed (red) and rpm over the whole drive, with
  duration, distance, top speed, peak rpm, max coolant (DriveRecorder.trace: ≤400 points, per-bucket max so short
  pulls show). DriveRecorderTest.traceKeepsPeaksWhenDownsampling. Emulator 1024x600 + 800x480 with a CSV built from
  the 20:37 log (emulator only, deleted after). Green.
- 00:09 Engine off (no live data 8 s): fast readings (rpm, speed, throttle, load, MAF...) and derived
  economy/boost/AFR/gear are cleared so the gauges show "--" instead of the last values; temps/fuel stay. No !! on
  value lookups anywhere. Green. Untested on the car.
- 00:10 Log scan of all 11 car session logs for errors: 183 "connect failed (null)/InvocationTargetException"
  lines, all at 16:16-16:53 with the head unit's Bluetooth off (already fixed earlier: the loop now waits for BT).
  Link-lost lines are the head unit restarting BT (known). Connect failures now log the real cause (unwrapped) and
  "(Bluetooth is off)". Green.
- 00:14 Fuel calibration: Trip → Since fill-up → "Filled up…" opens a card (in-page; an AlertDialog got the
  wrong density and clipped its field) with an optional pumped amount. TripBook keeps the tank before each reset
  (auto or manual) as lastTank; learn() = old × pumped/estimate, averaged over up to 5 tanks, only for tanks of 40+ km
  and 8+ L within ±40%. ObdManager multiplies the fuel rate by it. Saved in trips.txt ("cal", "lasttank").
  3 TripBookTest cases. Emulator: card, keypad, Save checked at 1024x600. Green.
- 00:15 Clear-codes dialog was clipped at 1024x600 (dialogs use the system density, not the theme's): the "engine OFF, ignition ON" line was cut off. Smaller, shorter text, that line first. Emulator checked (opened and cancelled, demo mode).
- 00:17 Self-review of this session's diff. Fixed in fuel calibration: entering the amount a few km after an auto-detected fill-up now still uses the tank before it (until 20 km), and a tank is compared only once even if rejected. Test extended. Green.
- 00:17 Rolling wrap-up #4 and end of session 2: report/README/HANDOFF current, build + all tests green, pushed, APK on E:. Lock released.
  Ideas for the next session: (1) climate decode once a recording with climate presses exists (backlog 1, still
  blocked); (2) the next car logs: check Performance focus rate (log 'Stream window' lines), cold-boot recording,
  5-60; (3) code health: split ObdManager's Innova stream loop into its own file (no behaviour change).
- 00:46 Session 3 (pick-up 00:45) start. Lock taken.
- 00:58 Code health: stream loop's scheduling rules (list choice, window length, hold, service-read timing) moved from ObdManager.innovaStreamLoop into obd/StreamPlan.kt as pure functions, same behaviour. StreamPlanTest (7 cases). Build + 61 tests green.
- 01:05 Range (distance to empty) card on the Trip page: fuel level (PID 2F) × 16 gal tank ÷ the car's own economy (fill-up trip once 40+ km, else saved drives totalling 60+ km); uses the calibrated fuel estimate; bar turns red under 12%. TripBook.rangeKm + test. Emulator 1024x600 and 800x480 fit (demo: 339 mi). Green (62 tests). Untested on the car: the PCM's fuel % may not be linear near empty.
- 01:20 Best 0-60 / 5-60 now saved across restarts (quick boot force-stops the app at every power-off, which wiped them). Every finished run (0-60, 5-60, 60-0, ¼ mile) is written to the session log. Performance → Reset: second tap within 4 s ('Clear bests too?') clears the saved bests. Emulator 1024x600 + 800x480 checked. Green.
- 01:27 Rolling wrap-up #5: report (session 3 section, checklist 10-12, freeze-frame + tank-size decisions), README, HANDOFF; build + 62 tests green; pushed; APK to E:.
- 01:28 End of session 3, lock released. Ideas for the next session: (1) climate decode once a recording with
  climate presses exists (still blocked; then make winter mode skip front defrost when it's already on);
  (2) Drive page: optionally show range under the fuel tile; (3) a unit test that replays a real drive through
  Motion with saved bests (prefs mock) to guard noteRuns; (4) keep the report current.
- 01:49 Session 4 (pick-up 01:45) start. Lock taken. No new car logs on E: (newest 22:13).
- 01:50 Drive page: the fuel tile's label shows range to empty ("FUEL · 339 MI", same TripBook.rangeKm as the Trip card; plain "Fuel level" until there's enough driving). Emulator 1024x600 + 800x480 fit. Green.
- 01:56 MotionBestsTest: fake SharedPreferences; a loaded best survives a slower run, a faster run replaces and saves it, Reset peaks keeps it, Clear bests removes it from prefs, empty prefs start empty (Motion.loadBests now internal for the test). Note: 0-60 starts halfway between the last stopped and first moving sample (±0.38 s at the car's speed rate); left as is, no real launch in the logs to tune against. Green (63 tests).
- 02:02 Fuel-low warning (non-critical): fuel level under Setup → 'Fuel below (% of tank)' (default 10%, steps of 5, 0 = off) shows 'Fuel low · 8% of the tank · about 30 mi left' (range from TripBook.rangeKm when known). WarningRules.evaluate takes rangeKm (before ageMs so trailing lambdas still work). WarningsTest.fuelLowShowsRangeLeft. Setup row checked at 1024x600. Green (64 tests). Banner itself not seen (demo fuel is 88%).
- 02:12 Rolling wrap-up #6: report (session 4 section, checklist 12, oil-reminder decision), README, HANDOFF; build + 64 tests green; pushed; APK to E:.
- 02:22 0-60/0-30/¼ mile start time: refined at the second moving sample by running the first two moving samples back to zero speed (Motion.refineLaunch, clamped between the last stopped and first moving sample; midpoint kept if they don't show acceleration). Was up to ±0.38 s off at the car's 0.76 s speed rate. Also fixed: the first launch segment's distance was counted twice (¼ mile ~0.03 s early). Tests: 8 launch phases all give 6.00±0.03 s; refineLaunch clamp cases; MotionBestsTest now exact. Green (66 tests). Untested on the car: assumes steady acceleration over the first ~1.5 s (if acceleration builds up gradually, the start lands a bit late and the time reads slightly short; never by more than one sample gap).
- 02:31 Checked the launch refinement on the 9 real pull-aways in the car logs (all gentle, first reading 1-3 km/h): extrapolating from whole-km/h readings that low is mostly rounding noise (±0.4 s either way). Refinement now only when the first moving reading is 3+ km/h (any hard launch); otherwise the midpoint as before. Phase test tolerance follows that. Green (66 tests).
- 02:40 Replayed all car logs (DriveReplayTest) after the launch change: same timers as before (no 0-60 in the logs; 0-30 8.22 s in the 16:44 drive). Its 'wrong gear' check flagged 20-44 ticks per drive, but they were real: 5th at 44-49 km/h ~850 rpm on coast-downs (18 rpm per km/h = 5th exactly) and 1st to 68 km/h at 6,100 rpm on the WOT pull. Limits now 1st > 85 km/h (past redline) / 5th+ < 40 km/h (below idle): 0-5 ticks per drive left, all the 1.5 s hold of the last gear through a mismatched rpm/speed pair while braking (e.g. '5' for 0.75 s at 20 km/h). Gear.kt unchanged.
- 02:47 Gear: when a reading doesn't match any gear and its rpm per km/h is over 1.25× the held gear's (or speed is under 8 km/h with the engine running), the held gear is dropped at once ('–') instead of held 1.5 s; an upshift's falling ratio still holds. GearRealDriveTest.dropsHeldGearWhenSlowingDown. Replay: flagged ticks 2/0/5/5 → 2/0/3/0 over the 4 drives; the WOT 1→6 test unchanged. Green (67 tests).
- 02:52 Rolling wrap-up #7 and end of session 4: report (02:50 status), HANDOFF; build + 67 tests green; pushed; APK to E:. Lock released.
  Ideas for the next session: (1) climate decode once a recording with climate presses exists (still blocked);
  (2) the next car logs: look for 'Run:' lines and check 0-60 start refinement on a real launch; check gear '–' while braking;
  (3) an app-side oil-change reminder only if the owner wants it (no odometer from the HT500, see report decisions).
- 02:46 Session 5 (pick-up 02:45) start. Lock taken. No new car logs on E: (newest 22:13). Note: session 4's log times run ~1 h ahead of its commit times (head-unit clock?); from here PC time (EST).
- 02:47 PidDecodeTest (6 cases): fast-PID formulas, signed EVAP/trans temp (below freezing), offsets, short replies give null for every PID, request shape, DTC descriptions incl. module '-xx' suffix. No code change needed. Green (73 tests).
- 02:49 Power-off warning (PREQB_POWEROFF/QB_POWEROFF) now saves trips.txt (TripLog.saveNow) and flushes the drive CSV (DriveRecorder.flushNow, ≤1 s) before the USB copy; they were every 30 s / 5 s, so the end of each drive could be lost. Receivers use ContextCompat RECEIVER_EXPORTED (on API 34 they silently failed to register; the head unit's 8.1 was fine) and log a failure. Emulator: broadcast → 'Head unit powering down' logged, trips.txt rewritten, no crash. Green.
- 02:50 Trip page: the first tab reads 'Last drive' when the saved drive ended 10+ min ago (it only closes when new data arrives, so after every restart it showed the previous drive as 'This drive'). Emulator 1024x600 with a planted 1 h old drive: 'Last drive' shown. Green.
- 02:51 800x480/160: Setup's warning rows (incl. session 4's 'Fuel below') fit; the label wraps to two lines, nothing clipped.
- 02:52 Rolling wrap-up #8: report (03:00 status, checklist 14), HANDOFF; build + 73 tests green; APK to E:; pushed.
- 02:52 Found: 'Transmission hot' was blind most of a highway drive (trans temp only from the service read, ≤15 min apart while moving; warnings dropped values >6 min old). WarningRules.SERVICE_VALUE_MAX_AGE_MS = 16 min for ford_tft while rpm is fresh; engine off and other values keep 6 min. WarningsTest.transTempFromServiceReadCountsWhileRunning. Green (74 tests).
- 02:54 Found in the car logs: coolant (PID 05) streamed only every ~3 min (16:44:43 → 16:47:23 → 16:50:21; 31 slow PIDs, 3 per 15 s window), ~13 min with Performance open (warnings ignore >6 min). StreamPlan.PRIORITY_SLOW (05, 42): one slow slot alternates them every normal window (~30 s apart), two slots rotate the other ~29 (~4 min). List length unchanged (HT500 splits ~10 values/s over the list), so RPM/speed rate unchanged. Fuel level counts for fuel-low up to 30 min old. StreamPlanTest (3 new/changed), WarningsTest. Green (76 tests). Untested on the car: check 'Stream window' lines show 05/42 alternating and the rate stays ~10/s.
- 02:55 Car logs: service reads take 15.9-31.7 s (first tire item up to 12 s, others ~3 s, trans 3-8 s); the 10-min-overdue one runs while moving, freezing the gauges that long. Now the moving read is trans temp + MIL only ('Trans check while moving' log line), tires wait for the next stop (nextServiceAt = now); requested reads keep tires. StreamPlan.serviceReadsTires + test; readMil split out. Green. Untested on the car.
- 02:56 Rolling wrap-up #9: report (stream/coolant, highway freeze, trans warning; checklist 14-15), HANDOFF; build + 77 tests green; APK to E:; pushed.
- 02:56 End of session 5. Build + 77 tests green, pushed, APK on E: (checked it contains this session's code). Lock released.
  Ideas for the next session: (1) climate decode once a recording with climate presses exists (still blocked);
  (2) Drive page tiles could dim a value that is old (e.g. intake air ~4 min between readings) — maybe show its age;
  (3) the ELM327 polling path (ObdManager ~line 1100, not used with the HT500) still rotates slow PIDs 2 at a time
  without the coolant/voltage priority; align it with StreamPlan.slowPicks if it's ever used;
  (4) next car logs: check 'Stream window' lists alternate 05/42 at ~10 values/s, and 'Trans check while moving' times.
