# Spike results — 1 Dec 2026

> Only measured numbers go here. Write "not measured" rather than estimating.

## Spike A — DeviceMesh

**Time spent:** Block 1 ___ · Block 2 ___ · Block 3 ___

| Risk | Status (retired / partial / not) | Evidence |
|---|---|---|
| M1 core on fake network | **retired** | `./gradlew :mesh-core:test`: 10/10 green (4 required tests + rogue-node test + 4 codec tests + smoke). Coordinator, worker, capability registry, least-load scheduler, heartbeat failure detector, migration, idempotent results, HMAC pairing all built |
| M2 real phones stable | **retired** (with a caveat) | 3 phones, 10-min soak #2: 0 % loss on both links. Caveat: wireless adb on the same phone breaks stability (soak #1), so demo/benchmarks must run with it off or over USB |
| M3 same core over real transport | **partially retired** | Same Coordinator/Worker code ran unchanged over Nearby: correct results, work split, survived a kill, worker rejoined on its own. NOT shown: a speed-up (mesh 7.6 % slower than Pixel alone, see below) |

Fake-network parameters (simulated, not phones): 1 coordinator + 3 workers, 24 tiles × 64 KB, 400 ms simulated compute per tile,
heartbeat 1 s, dead after 5 missed. Speed-up test: one radio per node at 2 MB/s, latency 20 ± 5 ms. Seeded and deterministic.

| Metric | Value |
|---|---|
| Fake: failover detect time | 4800 ms from kill (5018 ms since last heartbeat); expected ≈ 5 × 1 s heartbeat |
| Fake: failover recovery time | 441 ms (2 orphaned tasks reassigned and finished after death declared) |
| Fake: speed-up vs 1 node | 2.87× with 3 workers (9600 ms → 3338 ms); ceiling 3× |
| Fake: 10 % message drop | job correct; 10 messages dropped, 6 task retries |
| Fake: wrong pairing code | rejected, 0 tasks given to the rogue node |
| Real: discovery / connect time | Pixel 8: 7397 ms / 3465 ms · A31: 2079 ms / 5567 ms (1 sample each; coordinator = M04) |
| Real: RTT p50 / p95 | → A31: 96 / 331 ms (100/100 answered) · → Pixel 8: 168 / 1467 ms (98/100, 2 timeouts) |
| Real: throughput 100 KB / 1 MB | → A31: median 495 / 1374 kB/s · → Pixel 8: median 383 / 513 kB/s (effective = payload ÷ round trip; 10 and 5 runs) |
| Real: Pixel 8 tile job alone | 9260 ms for 24 tiles × 300k rounds (1 run) |
| Real: drops in 10 min with N phones | Soak #1 (3 phones, 10:12–10:22): **A31** 7/376 pings lost, 1 dead episode (~3.5 s, at 10:21:58). **Pixel 8** 37/376 lost (9.8 %), 5 dead episodes + 15 suspect over the session (10:08–10:22), then a Nearby `onDisconnected` at 10:22:11 and no auto-rejoin. Gate **not met** in this run. Confound: Pixel uses wireless adb over the same Wi-Fi. (376 not 600 rounds because each lost ping waits 3 s.)<br>Soak #2 (10:30:40–10:40:40, same 3 phones, **Pixel wireless debugging OFF**, rejoin fix installed): **0/466 lost for both workers**, zero suspect/dead/disconnect events. Pre-set threshold (≤ 2 % loss, no unrecovered disconnect) **met**. One run each, so the evidence that wireless adb caused soak #1's flapping is A/B but not repeated. |
| Real: disconnect detection time | Heartbeat detector: 5043 ms after last heartbeat (A31 airplane mode, Block 3). Nearby's own `onDisconnected` for that endpoint arrived ~48 s after the last heartbeat (15:29:22) |
| Real job: survives node kill? | **Yes.** Kill run 67 523 ms, result `e1c7721d80d9` = no-fault mesh run = Pixel-alone run (all 3 identical). A31's 2 in-flight tiles reassigned. Side effect: Pixel was falsely declared dead 3 s later (missed 5 heartbeats while A31 vanished; back after 3 s), so recovery took 9.2 s / 20.1 s |
| Real: tile job, 24 tiles × 1.5 M rounds | Pixel alone **48 189 ms** · mesh, no faults (M04 coordinates, Pixel + A31 compute) **51 834 ms** → mesh **7.6 % slower**. Split Pixel 18 / A31 6: A31 is roughly 4× slower per tile and the scheduler doesn't know it, so the job waits on A31's last tiles. Threshold "faster than Pixel alone" **not met** |

**What fought back:**
- Nearby BYTES payloads are capped at 32 KB (`MAX_BYTES_DATA_SIZE`), so 64 KB tiles and 1 MB tests needed fragmentation (added in mesh-core, unit-tested).
- The official Nearby manifest snippet caps `ACCESS_WIFI_STATE` and `CHANGE_WIFI_STATE` at `maxSdkVersion=32`. On Android 14 (M04) and 17 (Pixel 8):
  our Wi-Fi check crashed without `ACCESS_WIFI_STATE`, and Nearby 19.5.1 failed with `8033 MISSING_PERMISSION_CHANGE_WIFI_STATE`.
  Fixed by declaring both for all SDKs. Android 12 (A31) was unaffected.
- A failed Nearby call crashed the app; the mesh scope now logs errors instead.
- Soak #1: the Pixel 8 link flapped (heartbeats missed for 3–5 s at a time) and finally disconnected; the worker then
  never rejoined because it doesn't restart discovery after losing the coordinator (bug in our worker, not Nearby). Fixed + JVM test.
- Block 3: the A31 rejoined at 15:28:52 while airplane mode was reported on, so at least one radio was still active
  (likely Bluetooth: this Samsung lists bluetooth+wifi as toggleable in airplane mode). Not confirmed: an adb airplane toggle turned BT off.
- Block 3: A31 link flapped for ~1.5 min right after setup (15:25:21–15:26:53; first connect took 35 s after an 8012 IO error),
  then Nearby dropped it and the rejoin fix reconnected it. Cause unknown.
- Losing one worker briefly stalled the other link (Pixel false-dead for 3 s). Unexplained; possibly the hub's radio reconfiguring.

**Claude Code: autonomous vs needed the human:**

## Spike B — LifeCache

**Not run.** The participant chose DeviceMesh after Spike A (DECISIONS.md D-001), so no LifeCache numbers exist.

## Decision matrix

Not used: LifeCache was not spiked, so there was nothing to compare. The decision and its evidence are in `DECISIONS.md` D-001.

---

# Build results

## Phase 1 — speed (1 Dec 2026, simulated only: `env=fake`)

Changes: speed-aware scheduling (each phone's moving-average compute time, reported by workers; tasks go to the phone with
the earliest estimated finish), the coordinator computes too, tail re-execution (idle phone takes a copy of the in-flight
task expected to finish last, or one held by a SUSPECT phone; first result wins, the other copy is cancelled), adaptive
retry timeouts. Tests: `mesh-core/src/test/.../SchedulingTest.kt` (23/23 mesh-core tests green).

Simulated setup mirroring the spike: fast phone 400 ms/tile, slow phone 1600 ms/tile (4× slower, like Pixel 8 vs A31,
scaled 5× down), 24 tiles × 64 KB, 500 kB/s links, 50 ± 20 ms latency. Fastest phone alone = 9600 ms.

| Scenario (simulated) | Time | vs fastest alone |
|---|---|---|
| Fast + slow worker, coordinator idle, **speculation off** | 9854 ms | 2.6 % slower (reproduces the spike's real 7.6 % slowdown) |
| Fast + slow worker, coordinator idle, speculation on | 8241 ms | 14 % faster |
| Coordinator (fast) computes + fast + slow worker | 5017 ms | **1.91×** (ideal capacity 2.25×) |
| Worker killed mid-job (3 equal workers), speculation on | job done 3243 ms after the kill, before the DEAD verdict | — |
| Phone stalls 4 s (SUSPECT, not dead) | its tasks copied to a healthy phone; no false DEAD | — |

Learned speed matched the simulated cost exactly (400 ms for the fast phone); the 4×-slower phone got ≤ 1/3 of the fast phone's tiles.
**Not yet measured on real phones** (Phase 6).

## Phase 2 — workloads + capabilities (1 Dec 2026)

Engine: typed tasks (`hash`, `mandelbrot`, `fetch`, `label`); phones advertise the kinds they can run in every heartbeat
and the scheduler only matches capable phones; speed is learned per phone **per kind**. `mesh-core` 34/34 tests green
(`UseCaseTest`: tiled fractal = single render, fetch only reaches the phone with internet, a waiting job starts when a phone
gains the capability, gateway allow-list blocks non-HTTPS / other hosts / user-info tricks / odd ports, response capped).

**Emulator end-to-end check** (Medium_Phone_API_36.1, x86_64 release build, coordinator alone = 1 phone, no Nearby peers).
This verifies the full path Flutter → engine → executor → events → UI. These are **not** performance numbers
(emulator on a laptop CPU; real phones are measured in Phase 6).

| Use case | What happened |
|---|---|
| A. Fractal, 8×8 = 64 tiles | All 64 tiles rendered and assembled; legend credits the phone; `mandelbrot_job_ms=802` (emulator) |
| B. Gateway, weather for 4 cities | Real Open-Meteo data for Mumbai/Delhi/Bengaluru/Pune via the phone advertising `fetch`; `fetch_job_ms=2145`. Before the emulator had DNS, the screen correctly showed "no phone has internet" and the job waited |
| E. Photos, 4 synthetic test images | Text recognised exactly on all 3 signs ("EXIT GATE 4", "RELIEF CAMP WATER HERE", "ROAD CLOSED FLOODING"); scene labelled Sky / Building; search "flood" filtered to the matching photo; 110 KB sent for 4 photos; `label_job_ms=835` (emulator) |

**What fought back**
- Release build crashed creating the ML Kit clients (NPE): R8 stripped classes ML Kit loads by reflection. Fixed with keep
  rules (`app/android/app/proguard-rules.pro`) and lazy, guarded init (a phone where ML Kit fails just doesn't advertise `label`).
- A worker gaining a capability via heartbeat didn't re-run the scheduler, and the coordinator never refreshed its own
  capabilities: a waiting job stayed stuck. Both fixed, each with a test.
- The emulator (2 GB RAM) thrashed with the debug APK (load 40, ANR on focus); the release APK ran fine.
- Fractal colours look noisy near the set boundary (palette jumps too far between neighbouring iteration counts) → Phase 4.

## Phase 3 — security, privacy, robustness (1 Dec 2026, simulated only: `env=fake`)

Every property has a JVM test in `mesh-core/src/test/.../SecurityTest.kt` (mesh-core 50/50 green). The attacker is modelled
on the FakeNetwork: `tap` sees every byte on the air, `inject` replays or forges frames.

| Property | Test shows |
|---|---|
| Confidentiality | During a job, no byte on the air contains the task input marker or heartbeat field names; only OFFER/JOIN/DATA wire types appear |
| Integrity | Flipping any single byte of a sealed frame (header, ciphertext or tag) is rejected |
| Replay | Every captured worker frame replayed to the coordinator is rejected; replayed task assignments don't run again; no duplicate results |
| Reflection / cross-link / cross-session | A frame bounced back, moved to another phone's link, or carried into a new session fails |
| Wrong pairing code | Rejected once, told "wrong pairing code", stops retrying (1 rejection in 15 s), never gets work |
| Approval | Nobody gets work before Approve; both sides show the same verification code; a denied phone never returns; an approved phone that drops is re-admitted with no new request |
| Data minimisation | After a job every worker holds 0 results / 0 bytes; when the coordinator vanishes mid-job workers hold nothing within 50 ms and queued tasks never run |
| Fewer false "dead" | A phone whose radio stalls 2.5 s every 5 s, then once for 6 s: the old fixed detector declares it DEAD (false); the adaptive one doesn't |
| Real deaths still caught | Steady link: DEAD in 4.0–5.2 s after a kill (unchanged). Jittery link: `detect_ms_jittery_adaptive=9100` (cap 10 s) |

Phase 1 numbers re-run after the handshake was added (same simulated setup): fast + slow with speculation 8230 ms (was 8241),
off 9817 ms (was 9854), coordinator computes + 2 workers 5006 ms (was 5017). The small shift comes from join timing, not
from scheduling changes.

Emulator check (release build, coordinator alone): app starts with a random pairing code and the approval switch; the
coordinator screen shows "Encrypted session"; a 64-tile fractal job still completes. Worker-side approval and encryption
over Nearby need two real phones (Phase 6).

## Phase 4 — Flutter UX + simulator mode (1 Dec 2026)

Tests: mesh-core 53/53 (adds kill → DEAD → revive → rejoin and works again, `SlowedExecutor`, monotonic colour bands);
Dart 15/15 (adds smooth palette, job history, share-bar layout widget test).

**Emulator walkthrough** (release x86_64 build, simulator mode = coordinator + Sim-Fast 1×, Sim-Mid 1.5×, Sim-Slow 4×
slower, all on one emulator). Every number below is `env=sim`: it describes the simulator, **not** real phones.

| Check | What happened |
|---|---|
| Simulator start | 3 simulated phones joined through the encrypted OFFER/JOIN handshake within ~2 s; SIMULATED banner on every screen |
| Fractal, 8×8 | 64 tiles split coordinator 35 / Sim-Mid 13 / Sim-Fast 12 / Sim-Slow 4 (slowest phone got fewest); share bar and tile outlines agree |
| Shared internet | Real Open-Meteo weather for 4 cities, all 4 requests via Sim-Fast (the only "internet" phone; the coordinator hides its own) |
| Switch off Sim-Fast (idle) | DEAD 5.0 s after last heard; switched back on → rejoined automatically (`node_back`) |
| Switch off Sim-Mid mid-job (hash job, 24 tiles) | DEAD 5.0 s after last heard, 2 tasks moved, "All work from Sim-Mid recovered", correct result; the timeline told the story in plain language |
| Recent jobs | Each job listed with time and a per-phone share bar |

**What fought back**
- `JobHistory` subscribed to the platform channel in `main()` before Flutter's binding existed (crash in release, list
  stayed empty) → `WidgetsFlutterBinding.ensureInitialized()` first, plus a unit test.
- The share bar rendered 0 px tall (a `ColoredBox` without a child has no height in a Row) → stretch; caught by a widget test.
- Mesh view labels overlapped and two phones hashed to the same colour → elliptical layout; colours assigned in first-seen order.
- The simulated network can reorder messages, so a heartbeat sometimes overtook its JOIN and showed up as a red
  "Rejected" line. It's now dropped quietly (Nearby keeps messages in order on real phones anyway).
- The emulator repeatedly ran out of install space (79 MB APK, ~450 MB free) and System UI froze after reboots; a reboot
  before installing fixed it. Only our own app was uninstalled/reinstalled.

Not re-checked this phase: photo analysis on the emulator (no test photos on it; the only changes there are the share bar
and deleting picked-photo copies). Fractal default detail still needs tuning on real phones (Phase 6).

## Phase 5 — scalability evidence (1 Dec 2026, simulated only: `env=fake`)

`ScalabilityTest` (mesh-core 55/55): coordinator (computes too) + 0–15 workers on FakeNetwork, 96 tasks, links like simulator
mode (60 ± 30 ms, 700 kB/s per radio, every input leaves through the coordinator's radio, as in Nearby's star). Raw CSV:
`mesh-core/build/scalability.csv`; chart `docs/img/scalability.svg` (`tools/scalability_chart.py`).

| Phones | Compute-heavy (4 KB, 400 ms) | Balanced (32 KB, 200 ms) | Data-heavy (64 KB, 100 ms) |
|---|---|---|---|
| 1 | 38 400 ms (1.00×) | 19 200 ms (1.00×) | 9 600 ms (1.00×) |
| 2 | 19 313 ms (1.99×) | 9 772 ms (1.96×) | 5 900 ms (1.63×) |
| 4 | 9 735 ms (3.94×) | 5 028 ms (3.82×) | 4 874 ms (1.97×) |
| 8 | 4 985 ms (7.70×) | 3 857 ms (4.98×) | 5 217 ms (1.84×) |
| 12 | 3 403 ms (11.28×) | 3 974 ms (4.83×) | 5 625 ms (1.71×) |
| 16 | 2 590 ms (14.83×) | 4 041 ms (4.75×) | 5 959 ms (1.61×) |

Reading it: compute-heavy work scales at 91–99 % efficiency up to 16 phones. Balanced work flattens at about 5×: shipping
96 × 32 KB through one 700 kB/s radio takes about 4.5 s, so that's the floor. Data-heavy work peaks around 4 phones and then
slips, because extra phones add transfers (and backup copies) without adding usable compute. This is the motivation for
a cost-aware scheduler (README, limitations).

Failure at scale: 8 phones (compute-heavy), 2 workers silently killed 2 s into the job → correct result in 6 270 ms vs
4 985 ms healthy (+26 %).

## Phase 6 — real phones (1 Dec 2026, evening) — `env=real`

Phones: Pixel 8 (Android 17), Galaxy M04 SM-M045F (Android 14), Galaxy A31 SM-A315F (Android 12). Release build.
**Condition:** the Pixel stayed on **wireless adb** for all Phase 6 runs (the participant's choice; no instability was seen
in these runs, unlike spike soak #1). The A31's Wi-Fi signal was weak (RSSI −92 dBm). Raw logs: `logs/phase6/` (not committed).

**Run 1: joining + security (M04 coordinating, approval on).**
- Wrong pairing code on the A31: rejected 0.43 s after connecting; the A31 showed "wrong pairing code" and stopped.
- Correct code: A31 discovery 45 ms, connect 181 ms; session key derivation 84 ms (PBKDF2, 20k iterations).
- Approval: the 4-digit codes matched on both screens for both phones; both admitted.
- Finding: the A31 was falsely declared dead twice while idle (silent 6.8 s and 6.3 s; it came back each time, and once
  Nearby itself dropped and the A31 rejoined on its own). Workers were still scanning while connected. **Fix:** workers stop
  discovery once connected (re-scan only after losing the coordinator). No suspect/dead events in run 2b after the fix.

**Run 2: light fractal (144 tiles × 1,500 iterations), M04 coordinating.** Pixel alone 612 / 525 / 500 ms; mesh of 3
1555 / 1692 / 1388 ms → the mesh is **about 3× slower** (median 1555 vs 525 ms). Each tile computes in milliseconds, but a round trip over the radio takes
100+ ms, so the scheduler kept ~120 of 144 tiles on the coordinator. The real-phone version of the simulated "data-heavy"
case. Led to a Detail setting (Quick / Heavy / Benchmark) and to making the fastest phone the coordinator.

**Run 2b: Benchmark fractal (64 tiles × 60,000 iterations), Pixel coordinating.**

| Setup | Runs (ms) | Median |
|---|---|---|
| Pixel 8 alone | 8100, 8013, 7980 | 8013 ms |
| Galaxy M04 alone | 22061 | 22061 ms (1 run) |
| Galaxy A31 alone | 20969 | 20969 ms (1 run) |
| Mesh: Pixel (coordinator, computes) + M04 + A31 | 6380, 7802, 5401 | **6380 ms** |

- Mesh vs fastest phone alone: **1.26×** (median vs median; best run 1.48×).
- Mesh vs M04 alone: 3.46×; vs A31 alone: 3.29× (single baseline runs).
- Ideal from the measured single-phone rates (1/8.013 + 1/22.061 + 1/20.969 jobs/s) = 4.59 s (1.75×); the median reached 72 % of it.
- Tile split per run: Pixel 28/26/27, M04 28/18/30, A31 8/20/7. Tile cost varies a lot (tiles full of "inside" pixels are
  expensive), which explains the spread between runs.
- No suspect/dead events during the mesh runs.

**Run 3: offline photo analysis, 14 sample photos (Wikimedia Commons, see `sample_photos/CREDITS.md`), Pixel coordinating.**

| Run | Time | Split (Pixel / M04 / A31) |
|---|---|---|
| 3a #1 | 2582 ms | 7 / 3 / 4 |
| 3a #2 | 1803 ms | 7 / 3 / 4 |
| 3a #3 | 1888 ms | 7 / 4 / 3 |
| 3b: A31 switched to airplane mode ~3 s in | 3718 ms, all 14 analysed, correct | 9 / 5 / 0 |

- 4376 KB of downscaled JPEGs sent per run. Learned per-photo ML time: Pixel 284 ms, M04 336 ms, A31 384 ms.
- Search: "closed" and "exit" found the matching signs; "flood" found nothing (no such label or text in the results).
  The participant judged the labels and recognised text good.
- 3b: the job **finished before the A31 was declared dead** (job done 23:01:17.46; A31 suspect at +3.0 s, dead at
  23:01:18.93, 5102 ms after last heard). Its tasks were copied to healthy phones when it went quiet, so no migration was
  needed after the verdict.
- Side effect when the A31 came back: Nearby had upgraded both links to a **Wi-Fi Direct group hosted by the Pixel**. When
  the A31's link hit Nearby's own 30 s keep-alive timeout, Nearby's ReconnectManager re-hosted the Wi-Fi Direct group, which
  also broke the M04's channel. The M04 was declared dead (5111 ms after last heard), Nearby dropped both at 23:02:05, and both
  rejoined on their own within 1.5 s (A31) and 10 s (M04). No job was running. Same pattern as the spike's "losing one worker
  briefly stalls the other link", now explained by the Pixel's Nearby log.

**Run 3c: Pixel alone, same 14 photos:** 3794 / 3425 / 3633 ms (median 3633 ms).
→ Mesh of 3 (median 1888 ms) is **1.92× faster** than the Pixel alone for photo analysis.
Ideal from the learned per-photo times (compute only) is about 2.6×; the rest goes on sending 4.4 MB of photos.

**Pending A/B test (participant asked to keep it for later):** set Nearby `ConnectionType.NON_DISRUPTIVE` on advertising
and connection options, to see whether it avoids the shared Wi-Fi Direct group whose re-hosting dropped the M04 in 3b.
Docs don't say whether it prevents Wi-Fi Direct; expected trade-off is slower photo uploads. Measure before adopting.

**Run 4a: shared internet. M04 coordinating with no internet (mobile data off, Wi-Fi network forgotten); A31 also
offline; only the Pixel online.** The coordinator saw exactly one capable phone for `fetch` (`capable=1`), and every
request went through the Pixel:

| Job | Runs | Done by |
|---|---|---|
| Weather (Open-Meteo), 4 cities | 1191 / 734 / 648 ms (median 734 ms) | Pixel 4/4 each run |
| Internet check ×5 | 499 ms | Pixel 5/5 |

End to end: request over Nearby (M04 → Pixel), HTTPS fetch on the Pixel, answer back. The coordinator started this session
with approval off. The Pixel's disconnect afterwards was deliberate (detected via Nearby disconnect, 1.4 s after last heard).
Runs 4b (RTT/throughput) and 4c (10-min soak): not yet run.


## Spike — WebAssembly plugins for feature #5 (2 Dec 2026)

Question: can phones run plugins shared over the mesh safely and fast enough? The test plugin is the fractal tile renderer,
written in WebAssembly text (`plugins/mandelbrot/plugin.wat`, 496 bytes compiled). Its output must be **byte-identical**
to the built-in Kotlin renderer, and it was in every run below.

**Speed: one 100×75 tile, 1,000 iterations (best of several runs).**

| Runtime | Laptop JVM (`env=jvm`) | Emulator x86_64 (`env=emulator`) |
|---|---|---|
| Built-in Kotlin | 10 ms | 6–8 ms |
| Chicory (pure-Java WebAssembly interpreter) | 840 ms (84×) | 5,986–7,280 ms (~1,000×) |
| WebView WebAssembly (JIT-compiled) | n/a | 10–19 ms (8–15 ms compute) |

Emulator numbers aren't phone numbers. Re-run on the phones with Diagnostics → "WASM plugin speed".

**Sandbox: all checked by tests (JVM) or on the emulator.**
- A plugin that imports anything (e.g. WASI `fd_write`) is rejected before it runs. Garbage or incomplete modules are rejected.
- Memory: the plugin must declare a maximum within the cap (16 MiB). Growing past it fails and the task crashes cleanly.
  Initial memory above the cap is refused.
- Out-of-bounds access traps ("limit is 65536") and only fails that task. A plugin claiming a 2 GB output is refused.
- Runaway loop: Chicory stops it at the time limit (JVM test). In the WebView, the app kills the renderer process after the
  limit: stopped after 2,007–2,012 ms, the app process survived, and the next run started a fresh sandbox (emulator).
- Signed packages (ECDSA P-256): altered code, a fixed-up hash, or re-signing by another key are all caught (JVM).
  Sign + verify on Android's own crypto took 15 ms (emulator).
- Mesh: a fractal job of kind `plugin.mandelbrot` ran only on phones with the plugin and assembled to the same image (env=fake).

**Verdict: GO for real WebAssembly plugins (#5).** Use the WebView as the runtime on phones and Chicory as the validator
(and the JVM test runtime). See D-013.

## Feature #3 — failover (2 Dec 2026, simulated only: `env=fake`)

FakeNetwork (40 ms ± 10 ms links), one coordinator plus 3 workers, approval on, coordinator killed with no goodbye.
- Coordinator death → new coordinator (most cores) admitted both other phones: **8,200 ms**. That is 5 s silence
  detection, 3 s grace (in case the coordinator is only out of reach), then rejoining. No approval taps needed.
- Fractal job (24 tiles, 1.2 s each) submitted by a worker, coordinator killed at 12/24 done: finished with the correct
  image. The 12 missing tiles were resent; 10 results computed during the outage were handed over instead of recomputed;
  the surviving phones computed 24 tiles in total, so no tile was computed twice.
- Submitter first in line: it took over and finished its own job. First in line dead too: the next one took over after
  its turn (6 s later) and the job finished.
- An unknown phone joining the new coordinator still needs approval.
- Earlier simulated benchmarks re-run with the roster traffic: fast + slow 8,236 ms (was 8,230), tail without
  speculation 9,814 ms (was 9,817).

Real phones: not yet run. Demo B plan: start a fractal on a worker, put the coordinator in airplane mode, watch the
mesh re-form and the image finish. Measure with `failover_rejoin_ms` (BENCH, on each worker).

## Feature #5 — plugin marketplace (3 Dec 2026)

**env=fake** (JVM, FakeNetwork, plugins run in Chicory), `PluginMarketTest`, 9 tests:
- Julia plugin shared by a worker reached the other 3 phones (not echoed back). 2 accepted, 1 declined. An 8-tile job
  ran only on the phones that accepted it (`ran={C=3, A=2, B=3, D=0}`) and the image is byte-identical to a Kotlin
  reference renderer.
- Runaway plugin (1.5 s limit in the test): job stopped with "task 0 failed on 2 phones: plugin ran longer than 1500 ms
  and was stopped"; each phone ran it once; the next job finished normally. A worker that submitted the job got the
  same error.
- Rejected before the user is asked: one byte of code changed (hash mismatch); code and hash changed (signature);
  plugin asking for `env.http_get`; older version; same id from another publisher; id `../../evil`; a package changed on
  disk (dropped at load).

**env=sim** (emulator `DeviceMesh_API_36.1`, simulator mode, plugins in the WebView, 3 simulated phones; simulated
phones run on the emulator's CPU and share its WebView, so times are not real measurements):
- Publisher key created in the Android Keystore. Julia published and shared: Sim-Fast and Sim-Mid installed it,
  Sim-Slow's simulated user declined. 64-tile Julia job (Quick): 3,512 ms the first time, 710 ms the second; Sim-Slow
  got no tiles.
- Tampered copy and network-asking plugin: rejected by all 3 simulated phones with the reason shown in the timeline.
- Never-ending plugin: tasks stopped at the 10 s limit (renderer killed), job stopped after ~20 s with "task 1 failed on
  2 phones: plugin ran longer than 10000 ms and was stopped". The app kept running (same process), and the next Julia
  job ran on a fresh WebView.

Real phones: not yet run. Demo D plan: publish Julia on one phone, accept on two, decline on one, render; then the
tampered copy and the never-ending plugin.

**Document scanner plugin (4 Dec 2026), env=fake** (JVM, Chicory), `DocScanTest`, 4 tests:
- The plugin's output is byte-identical to the Kotlin reference, strip by strip.
- A page cut into 2, 3 or 7 strips assembles to exactly the same scan as the page in one piece (no seams).
- Synthetic page with light falling off to the right and a soft shadow (shadowed paper darker than lit ink, so one
  global threshold cannot separate them): `BENCH spike=plugin env=fake metric=docscan_quality ink_black_pct=100
  paper_white_pct=100`. A synthetic page, not a photo: real-photo quality is judged by eye on the phones.
- Whole-page tasks (multi-page mode) give the same scan as the strips, for pages of different sizes (5th test).
- **env=sim** (emulator `DeviceMesh_API_36.1`, simulator mode, 4 Dec): 6 synthetic register pages (1200 × 1600, 11.5 MP):
  mesh 20,987 ms (Emulator 4 pages, Sim-Mid 2), this phone only 5,242 ms. **Not a measurement**: the simulated phones
  are deliberately slowed copies running on the emulator's own CPU, so the mesh can only lose here. Recorded to show
  the comparison works, not to compare.
- Real phones: not yet run. Plan: 1 page and 10 pages, each on the mesh (Pixel + M04 + A31) and on this phone only;
  record every `docscan_ms` line with the conditions (Pixel on wireless adb).

## Feature #8 — live task chart + "Why this phone?" (3 Dec 2026)

**env=fake**, `WhyTest` (3 tests): all 30 tasks of a job carry an explanation and a send time; the explained phone is
the one that ran the task; whenever the reason is "earliest estimated finish", the chosen phone's estimate is ≤ every
free phone's estimate. Example from the test: `Earliest estimated finish: ~800 ms | SLOW: 800 1 queued, ~400 ms per
task | FAST: 300 busy: 2 tasks queued (~100 ms per task) | NOPE: can't run work`. Pinned stages, retries after a failure
and backup copies give their own reasons; a phone that submitted a job gets the timing and reasons too.
All 104 engine tests and 25 Dart tests pass.

**env=sim** (emulator): the fractal screen shows the chart for all 4 phones; tapping a tile or a bar opens the
explanation (e.g. tile 7 went to Sim-Slow at the start because no speeds were known yet and the other three already
had 2 tasks queued). Times in simulator mode are not real measurements.

## Feature #9 — trust controls (3 Dec 2026)

**env=fake**, `TrustTest` (6 tests): pause rules (owner, charging only, battery floor, heat; warm → 50 % cap). A paused
phone got no tasks, its "why" note read "paused: battery 12% is below its 15% floor", and after it resumed it got
tasks again (the resume is on the timeline). CPU cap 25 %: `BENCH spike=trust env=fake metric=cpu_cap_share value=9
cap_pct=25 a=31 b=9`; the scheduler learned the capped phone's time as 600–1,000 ms (200 ms of real work). The activity
log records kind, duration and outcome and knows what is running. A removed phone lost its tasks to the other phone
(the job finished with all 20 items), was told it was declined, and its name is in the roster's ban list; a coordinator
started with that ban list turns it away.

**env=sim** (emulator, simulator mode): with this phone paused, a 64-tile fractal ran only on the simulated phones
(30 / 21 / 13, this phone 0) and "Why this phone?" listed this phone as "paused: paused by its owner". After resuming,
it showed as alive again. Removing Sim-Slow took it off the mesh and it did not come back. During a room snapshot the
red "The mesh is using this phone's microphone right now" bar appeared over the Sensing screen and went away when the
reading finished; "What ran on this phone" listed the snapshot task (2,256 ms).

## Feature #7 — join by QR code (3 Dec 2026)

**env=emulator:** the coordinator screen shows the QR code; decoding the screenshot with OpenCV gave
`devicemesh:join?code=775143&mesh=sdk_gphone64_x86_64`. Dart tests: encode/parse round-trip, other QR codes and bad codes
ignored. Not yet tested: scanning with a phone camera (the emulator has no real camera), which needs the phone session.

## 4 Dec 2026 phone session (partial) — `env=real`

Phones: Pixel 8, Galaxy M04, Galaxy A31 (same as Phase 6). **Condition:** the Pixel and the A31 were on **wireless adb**;
the M04 on USB. Release build of 4 Dec (before the UI revamp). Raw logs: `logs/4dec/` (not committed). Only numbers
read from those logs are listed; the session's other sections are still owed (see `docs/PHONE_TEST_4DEC.md`).

**Feature #3, kill the coordinator (2 runs).** The Pixel was coordinating and was taken off the mesh. Both times the A31
(first in line) took over and the M04 rejoined it without an approval tap.

| Run | A31 took over | M04 `failover_rejoin_ms` (outage seen by the worker) |
|---|---|---|
| 1 | yes (takeover turn 3 s) | **5787 ms** |
| 2 | yes, `took_over term=2 members=2`, 3.2 s after its turn started | **6866 ms** |

The outage is timed from the moment the M04 decided the coordinator was gone (`Worker.lostCoordinator`) to its rejoin,
so it leaves out the detection time (up to 5 s of silence, less if Nearby reports the disconnect first). It is not
directly comparable with the simulated 8.2 s (D-014), which starts at the kill. The third run (and one with a job
running) is still owed.

**Feature #5, WebAssembly plugin speed** (Diagnostics → "WASM plugin speed": one 100×75 tile, 1,000 iterations, best of
several runs; WebView output byte-identical to Kotlin in every run, `same=true`):

| Phone | Built-in Kotlin | WebView WebAssembly (compute only) | Chicory interpreter | Sign + verify (ECDSA P-256) | Runaway plugin stopped after |
|---|---|---|---|---|---|
| Galaxy M04 | 17 ms | 23 ms (18 ms) | 19,546 ms | 13 ms | 2,044 ms (2 s limit; renderer killed, app survived) |
| Galaxy A31 | 16 ms | 15 ms (12 ms) | 16,992 ms | 4 ms | 2,007 ms (same) |

So on phones the WebView runs plugins at about the speed of built-in code; Chicory is only usable as the validator (D-013).
Pixel 8: no lines in the pulled log (its wireless adb log was empty for this part).

**Joining:** discovery 201–421 ms (A31, 6 joins) and 1,321–4,335 ms (M04, 7 joins); connect 336–873 ms (A31) and
1,315–3,976 ms (M04).

**By eye (participant), no numbers:** plugin marketplace demo passed (publish, accept/decline, tampered and never-ending
plugin refused or stopped); trust controls passed. **Failed / open:** live interpreter in both directions (self-test
works); QR join "took too long" on one phone (scanner settings changed since, not re-tested).

## Feature #10 — Relay (4 Dec 2026)

**env=fake** (`RelayTest`, 11 tests): a check-in posted on a phone with no signal went out through the only phone with
signal: `BENCH relay_delivery_ms value=2076` with a simulated 2,000 ms SMS send. Handover when the sender loses signal
(attempt 2 via the next phone), when the sender vanishes, and after the coordinator dies; no double text on a repeated
request; the phone number never appears on the shared board.

**env=sim** (emulator, simulator mode; simulated phones never send real SMS, they pretend for 800 ms):
- Check-in from the emulator phone (no SIM), sent via Sim-Fast: 904 ms from post to "sent".
- SOS with every simulated phone's signal off: waited; after switching Sim-Mid's signal on it went out via Sim-Mid,
  26,822 ms after posting (most of that is the wait for signal).

**Real SMS: not yet tested** (needs two phones with SIMs and a receiving number; `docs/PHONE_TEST_4DEC.md` §12).

## 5 Dec 2026 — searchable PDF, multi-hop, group chat, saved groups, synced speakers (simulated: `env=fake`)

All numbers here are from FakeNetwork in virtual time. Nothing in this section was measured on phones.

**Searchable PDF** (`OcrTest`, 4 tests): six pages shared across phones come back in page order; a phone without the text
model gets no page; with 1.5 s per page (simulated), the mesh finished faster than one phone doing all six (6 × 1.5 s).
Real runs log `BENCH ocr_ms where=mesh|this_phone` and `BENCH scan_pdf_ms`.

**Multi-hop** (`HopTest`, 9 tests; links 40 ± 10 ms):
- A, B, C, D in a line: D received A's message once, 3 hops, via C. A square with a diagonal delivered once to every phone
  and the extra copies were dropped. A hop limit of 2 stopped the packet before the third phone. A packet for C stopped at C.
- K (coordinator), B (in range), F (out of K's range): F linked to B and appeared at K as 2 hops via B, role "relay".
  F → K and K → F chat both arrived with hops = 2. An SOS posted on F reached K's Relay outbox with from = F.
- A phone with the wrong pairing code got no hop link, received nothing and was not listed as reachable.
- Control: with extended range off, F was unreachable while chat inside the range still worked.

**Synced speakers** (`SpeakerTest`, 4 tests): three phones with steady clocks 0, −73 s and +412 s apart, extended range,
F two hops away. After 20 s every phone's estimate of the coordinator's clock was within its own error bound (half the
best round trip) and within 25 ms. Real runs log `BENCH clock_offset_ms`, `BENCH speaker_start_late_ms` and
`BENCH speaker_error_ms` (player position against the plan; speaker output delay not included).

**Saved groups:** Dart unit tests only (`saved_group_test.dart`); no timing involved.

- A coordinator whose name sorts first still admits every phone in range (regression test for the bug below).

**Emulator run-through, 5 Dec (`env=sim`, release build on the DeviceMesh_API_36.1 emulator, simulator mode).**
Two bugs found and fixed:
- With extended range, the simulated phones never joined: the coordinator (named "Emulator", which sorts before
  "Sim-…") opened hop links to them, which took over their coordinator links. Fixed: the coordinator opens no hop links.
  After the fix all three in-range phones joined and Sim-Far showed as 2 hops via Sim-Fast.
- Synced speakers: correcting by seek never settled (+600 ms, 24 seeks in 24 s). After switching to speed nudging,
  the coordinator's own player went from −233 ms at start to within 40 ms after ~5 s, then stayed within ±20 ms
  with 0 seeks (`BENCH speaker_error_ms`, one run).

Also seen working: chat to Sim-Far and its reply (2 hops); searchable PDF of 3 register pages, 165 words, text read
on 3 phones in 6,053 ms, PDF written in 446 ms (one run, simulated phones share one CPU), and the PDF viewer's search
found "H70" on the scanned handwriting; saved group card and automatic rejoin on launch.

**Totals:** 154 engine tests, 73 Dart tests, all passing.

## 5–6 Dec 2026 phone session — `env=real` (Pixel 8 on wireless adb)

Pixel 8 coordinator, Galaxy M04 and Galaxy A31 workers, side by side; Extended range off (script: `docs/PHONE_TEST_5DEC.md`).

**What the participant saw and heard (pass / fail, no numbers):** metronome and a song played in step on all three
phones by ear; the document scanner worked, including photos from the camera; group chat text and file sharing
worked; *Rejoin* and *Open straight into this group* both worked.

**Measured (M04 log only, `logs/5dec_test/R9ZW800F19Z.log`, not committed):**
- 6 plays started 1–2 ms after the planned moment (`speaker_start_late_ms`).
- 244 `speaker_error_ms` samples over ~16 min, clock error bound 21–36 ms, **0 seeks**.
- At the start of a play and at each loop point, the M04's player read 228–534 ms behind. Speed nudging brought it
  within 40 ms in 7–10 s (2 s once). After settling, 133 of 171 samples were within ±15 ms (steady value about −10 ms,
  inside the 10 ms dead band, so it is left alone).
- The drop at the loop point is the M04's MediaPlayer restarting the track. Not fixed. Songs no longer repeat by default
  (the metronome still does).

**Not captured:** the Pixel's log buffer rolled over before it was pulled, so this session's OCR / PDF timings are lost;
the A31 was offline in adb. No PDF numbers are claimed from this session.


## 6 Dec 2026 — Transcribe, Video shrink, Photo shrink (emulator simulator: `env=sim`)
One emulator (DeviceMesh_API_36.1, x86_64) running the simulator: the coordinator plus Sim-Fast / Sim-Mid / Sim-Slow,
which run the **same executors** slowed down, on the emulator's CPU. These show the jobs work end to end; the times are
**not** speed measurements (the virtual phones share one CPU and the radio is simulated).
mesh-core: `MediaJobsTest` (5 tests, `env=fake`) covers the photo size maths, cutting audio at quiet moments,
downsampling, the video segment plan, and transcription shared out only to phones with the model. 159 engine tests pass.

| Job | Input | Result | Who did it | Time (`env=sim`) |
|---|---|---|---|---|
| Transcribe (English) | 98.9 s TTS speech (WAV) | 4 pieces, 258 words, in order with timestamps, 0 failed | Emulator 2, Sim-Fast 1, Sim-Mid 1 | 34.1 s (decode 477 ms) |
| Video shrink | 1280×720, 20 s, 30 fps test clip (6.1 MB, mp4v) | 8 segments, frames in = frames out in every one; the joined MP4 decodes, 600 frames at 30 fps | Emulator 3, Sim-Fast 2, Sim-Mid 3 (one tail copy seen) | 13.2 s (split 227 ms, join 231 ms) |
| Photo shrink (Medium) | 6 photos, 4000×3000, 26.6 MB | 672 KB in all (98 % smaller), 0 failed | Emulator 6 | 5.5 s |

Notes:
- Photo shrink stayed on the coordinator: with about 4.6 MB to send per photo, the scheduler's earliest-finish estimate
  preferred doing it locally over the simulated radio. That is the expected behaviour for data-heavy work.
- The synthetic video clip was already low-bitrate, so the first run came out *larger* (6.1 → 7.0 MB). Fixed: the
  target bitrate is now capped at 60 % of the source's, and the screen says "% larger" if that ever happens.
- Real-phone numbers for these jobs: still to be measured (`docs/PHONE_TEST_6DEC.md`).
