# Build plan (approved 1 Dec 2026)

All building is verified on the laptop (JVM tests, Dart tests, simulator mode). Real phones are tested **once, at the end**
(Phase 6), with all 3 phones and wireless adb off. Commit at the end of each phase after its tests pass.

## Use cases (demo order)
1. **A. Mesh fractal renderer** (simple): Mandelbrot tiles rendered across phones, coloured by which phone drew them.
   Kill a phone → its tiles re-render elsewhere. Explains partitioning + migration.
2. **B. Shared internet gateway** (simple): only one phone has internet; others send small requests (weather, message, SOS)
   through it. Explains capability negotiation (the PS's own "Phone D provides network" example).
3. **E. Offline photo analysis** (hero): one phone captures/picks photos; ML Kit image labelling + text recognition run
   across all phones; results come back as a searchable album with per-photo provenance (which phone did it).
The synthetic hash job stays as a controlled benchmark.

## Phases
| # | When | Phase | Exit criterion |
|---|---|---|---|
| 1 | Dec 1–2 | **Speed**: speed-aware scheduling (measured per-phone task time), coordinator computes too, tail re-execution (first result wins), adaptive timeouts | Simulated mix of fast + 4×-slower phones beats the fastest phone alone |
| 2 | Dec 2 | **Workloads + capabilities**: typed tasks with requirements; use cases A, B, E; camera/gallery input | Each use case runs end-to-end on emulator/simulator; capability matching tested |
| 3 | Dec 3 | **Security, privacy, robustness**: per-session key + AES-GCM, replay protection, coordinator approves joiners (Nearby auth token), data minimisation, fewer false "dead" | Every security property has a JVM test |
| 4 | Dec 3–4 | **Flutter UX + simulator mode**: use-case picker, live mesh view, per-phone progress, event timeline, results album; in-process simulator clearly labelled SIMULATED | Full UI flow works on an emulator |
| 5 | Dec 4 | **Scalability evidence + docs**: 2–16 node simulated sweep, README, architecture diagram, limitations | Drafts done; all simulated numbers labelled |
| 6 | Dec 4 eve / 5 AM | **Full pipeline test on 3 phones**: soak, benchmarks (single vs mesh), kill, rejoin, wrong pairing code; screen recordings | Every README number measured; bug fixes only |
| 7 | Dec 5 | **Demo video + submission** | Submitted evening of Dec 5; Dec 6 buffer |

## Known risk
All real-device testing is deferred to Phase 6, so ML Kit speed or Nearby issues in the new app surface late.
Optional mitigation: a 20-minute 2-phone smoke test after Phase 2.

## Participant, in parallel
Check the kick-off email for the exact submission time/platform and whether an APK is required.
