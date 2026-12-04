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


---

# Plan v2: feature build to the deadline (approved 2 Dec 2026)

Phases 1–5 and most of Phase 6 are done (see RESULTS.md). The build window now runs to the **deadline: 6 Dec 2026,
11:59 pm IST**; aim to submit the evening of 6 Dec with a few hours' buffer. Same working rule as before: build and verify
on the laptop first (JVM tests, Dart tests, simulator), then test on all phones together (participant is adding a 4th phone).

| # | Feature | Video? | Risk / fallback |
|---|---|---|---|
| 1 | **Pipeline jobs**: items flow through stages that need different abilities; stages overlap across phones; streams stay open for live input; stages can be pinned to a phone (falls back if it dies) | Powers demo A | Medium |
| 2 | **Live interpreter**: mic → speech-to-text → translate → speak, each on a different phone, offline, Hindi ⇄ English (both directions) | 🎬 Demo A | Medium. Vosk speech models bundled in the APK; ML Kit translation models download once |
| 3 | **Kill the coordinator**: failover to the most capable remaining phone, finishing from results workers hold; any phone can submit jobs | 🎬 Demo B | High. Built 2 Dec (D-014), JVM-tested; needs the real-phone run. Fallback: kill a worker mid-pipeline |
| 4 | **Disaster photo triage + on-device privacy blur**: faces blurred on the owner's phone before sending; summary out via the online phone | 🎬 Demo C | Low–medium |
| 5 | **Plugin marketplace**: sandboxed, signed WebAssembly plugins shared phone-to-phone over the mesh, installed with consent, advertised as capabilities | 🎬 Demo D | Medium. Built 3 Dec (D-015) on the WebView + Chicory runtime (D-013); JVM-tested and run in simulator mode; needs the real-phone run |
| 6 | **Sensing mesh + remote camera**: room snapshot (noise, light, motion, battery); another phone as camera; synchronized multi-phone capture | 10 s cut | Low–medium |
| 7 | **Join by QR code** | Opening shot | Built 3 Dec (D-018); scanning needs the phone session |
| 8 | **Live task chart + "Why this phone?"** | In every demo | Built 3 Dec (D-016): fractal, plugin, photo, gateway and interpreter screens |
| 9 | **Trust controls**: battery floor, charging-only, CPU cap, thermal back-off, "mesh is using your mic/camera" indicator, "What ran on my phone" log, remove/ban | 5 s cut | Built 3 Dec (D-017), JVM-tested and run in simulator mode |

| 10 | **Relay ("one bar of signal")**: check-ins / SOS from any phone, sent as real SMS by whichever phone has signal; handover when it loses signal; positions shared in the group (added 4 Dec, D-021; the last feature) | Replaces the weather part of demo B | Low–medium. Real SMS needs a SIM with credit on at least two phones |

Schedule: 2 Dec #1 + #2 · 3 Dec #2 finish, #6, WebAssembly test · 4 Dec #3, phone run 4b + NON_DISRUPTIVE A/B ·
5 Dec #5, #8, #9, #7, full phone re-test · 6 Dec UX overhaul, video, README, submit.

Video (~4 min): hook + QR join → A interpreter → C photo triage → B kill the coordinator → D marketplace → architecture,
measured results, sensing cut, scalability, next steps.
