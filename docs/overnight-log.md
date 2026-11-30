# Overnight log (2026-11-29 → 30)

- 22:46 Session 1 start. Branch overnight-2026-11-30 created from main; committed the existing uncommitted
  work ("Climate control, winter mode, USB auto-copy, module-scan fix"). Build + tests green. Lock file gitignored.
- 22:51 Backlog 1 (climate decode): BLOCKED. The only mcu_*.txt after 21:00 on E: is 21:00:33 (no climate). The 22:00
  session's recording (1171 msgs, 48× 0x58500, with front-defrost/fan/recirc sends at 22:02-22:03) never reached the stick.
- 22:51 Module scan fix (from the 22:00 log): modules 02/1F lost their reply tails, shifting all later answers.
  Innova.kt: InnovaParser.flushStalled + 250 ms poll in request(); moduleCodes keeps late reports (takeLateReports),
  ObdManager merges them. New ModuleScanReplayTest (2). docs/innova-protocol.md updated. Tests green.
