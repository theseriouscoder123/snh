# DeviceMesh: nearby phones become one computer

**SNH'26 · App Development track · SNH-AD-04 (DeviceMesh)**
Participant: _(name)_ · Registration ID: _(ID)_

DeviceMesh lets a few Android phones in the same room form a temporary, encrypted compute mesh, with no internet
and no server. One phone coordinates. Every phone advertises what it can do (CPU speed, ML, internet), the work is split
across them, and if a phone dies mid-job its work moves to the others automatically.

> Demo video: _(link, added in Phase 7)_ · APK: _(link)_

---

## 1. The problem

Every phone has a CPU, a camera, ML accelerators and sometimes a network connection, but apps treat each phone as an
island. When five people are in a room (a field team, a classroom, a relief camp), the spare capacity of the other four
phones is wasted, and the one phone with mobile data can't help the others.

**Who it's for:** small groups that need compute or connectivity where there's little or none: field surveys, disaster
response, classrooms, events.

## 2. What it does, mapped to the problem statement

| Expected output (SNH-AD-04) | How DeviceMesh does it | Where | Tested by |
|---|---|---|---|
| **Multi-device discovery** | Google Nearby Connections (Bluetooth + Wi-Fi, P2P_STAR). Workers find the coordinator and rejoin on their own after a drop | `engine/NearbyTransport.kt`, `Worker.kt` | `MeshJobTest` (rejoin, kill → revive) |
| **Capability exchange** | Every heartbeat carries cores, RAM, battery, camera/mic and the **task kinds the phone can run right now** (`fetch` only while it has validated internet, `label` only if ML Kit started) | `protocol/Protocol.kt`, `engine/Executors.kt` | `UseCaseTest` (fetch only goes to the internet phone, job waits until a phone gains the capability) |
| **Workload distribution** | Earliest-estimated-finish scheduling using each phone's learned speed per task kind. A 4× slower phone gets about 4× fewer tasks. The coordinator computes too | `Coordinator.kt` | `SchedulingTest` |
| **Distributed execution** | Three real use cases: **A. mesh fractal**, **B. shared internet gateway**, **E. offline photo analysis with on-device ML Kit** | `job/`, `engine/Executors.kt`, `app/lib/screens/` | `UseCaseTest`, emulator walkthroughs |
| **Device failure handling** | Heartbeat failure detector (suspect after 3 s, dead after 5 s on a steady link, adaptive on jittery ones). Tail re-execution: an idle phone copies a slow or suspect phone's task and the first result wins. Dead phones' tasks migrate to the front of the queue | `Coordinator.kt` | `MeshJobTest`, `SecurityTest` (false-dead tests), `ScalabilityTest` |
| **Result aggregation** | Results are idempotent by task id (duplicates from retries or copies are ignored) and assembled in order: fractal image, weather list, searchable photo album | `Coordinator.kt`, `job/*` | `UseCaseTest` (tiled fractal == single render) |
| **Security controls** | Pairing code → per-session key → **per-link AES-256-GCM** with replay protection; the coordinator **approves each phone** (4-digit code on both screens); allow-listed gateway (no open proxy); data minimisation (workers delete results when a job ends) | `security/Security.kt`, `Coordinator.kt`, `Worker.kt`, `job/Gateway.kt` | `SecurityTest` (one test per property) |

### The three use cases

- **A. Mesh fractal.** A Mandelbrot image is cut into tiles that render on different phones. Each tile is outlined in the
  colour of the phone that drew it, so the partitioning and any migration are visible at a glance.
- **B. Shared internet.** Phones without internet send small, typed requests (weather for a city, an internet check)
  through whichever phone currently has internet. Only two HTTPS hosts are allow-listed, with no redirects and a size cap,
  so the gateway phone can never be used as an open proxy.
- **E. Offline photo analysis (hero).** Photos are downscaled on the coordinator and spread across phones. Each phone runs
  ML Kit image labelling and text recognition **on-device**. The result is a searchable album ("flood", "exit") with no
  internet and no cloud.

There is also a **simulator mode** ("Try the simulator") that runs the same engine with three simulated phones on one
device, so the app can be explored without three phones. Every simulator screen carries a **SIMULATED** banner.

## 3. Architecture

```mermaid
flowchart LR
  subgraph Phone["Each Android phone"]
    UI["Flutter UI<br/>setup · live mesh · use cases · timeline"]
    subgraph Native["Kotlin, in a foreground service"]
      ME["MeshEngine<br/>session, executors, events"]
      subgraph Core["mesh-core (pure Kotlin, no Android)"]
        CO["Coordinator<br/>registry · scheduler · failure detector<br/>migration · aggregation"]
        WO["Worker<br/>handshake · heartbeats · execute"]
        SEC["SecureLink<br/>AES-GCM · replay window"]
        TR["Transport interface"]
      end
      EX["Executors<br/>Mandelbrot · HTTPS gateway · ML Kit"]
      NT["NearbyTransport<br/>(Nearby Connections)"]
    end
  end
  UI -- "MethodChannel (commands)" --> ME
  ME -- "EventChannel (state 2 Hz, job events)" --> UI
  ME --> CO
  ME --> WO
  CO --> SEC
  WO --> SEC
  SEC --> TR
  TR --> NT
  ME --> EX
  NT -. "Bluetooth / Wi-Fi, encrypted frames" .- Other["Other phones"]
  TR -. "tests + simulator" .-> FN["FakeNetwork<br/>(virtual time)"]
```

- **Flutter** draws all the UI and talks to the native engine over one MethodChannel (commands) and two EventChannels
  (the state snapshot twice a second, and per-task job events).
- **mesh-core** holds all the mesh logic in pure Kotlin with no Android imports. It's tested on the JVM against a
  deterministic `FakeNetwork` in virtual time, so a 10-second failover test runs in milliseconds. The same
  Coordinator/Worker code runs over Nearby on phones, over `FakeNetwork` in tests, and in the in-app simulator.
- **One coordinator per session** (the phone that starts it) also computes. Workers are any phones that join with the
  pairing code.

### A job, end to end

```mermaid
sequenceDiagram
  participant C as Coordinator
  participant W as Worker
  W->>C: Nearby connect
  C->>W: OFFER (session salt, nonce)
  W->>C: JOIN (nonce + encrypted Hello with capabilities)
  Note over C: wrong code → can't decrypt → "wrong pairing code", disconnect
  C-->>C: user taps Approve (4-digit code shown on both phones)
  C->>W: Welcome
  loop every 1 s
    W->>C: Heartbeat (capabilities, battery, task kinds)
  end
  C->>W: TaskAssign (kind, input bytes)
  W->>C: TaskResult (output, compute ms)
  Note over C: learns W's speed; next tasks go to whoever finishes earliest
  Note over C,W: W silent 3 s → SUSPECT: copy its task to an idle phone<br/>silent 5 s → DEAD: migrate its remaining tasks
  C->>W: JobDone → W deletes cached results
```

### Security model

| Threat | Control |
|---|---|
| Eavesdropping | Every frame is AES-256-GCM encrypted. The link key comes from the pairing code (PBKDF2, **random salt per session**) and both phones' random nonces, so it's **unique per link** |
| Tampering / forged messages | GCM authentication tag; any flipped byte is rejected |
| Replay, reflection, cross-link replay | Sequence numbers in the nonce plus a 64-frame replay window per link; a direction byte; per-link keys |
| Stranger with the code | The coordinator approves each phone, comparing a 4-digit code derived from the link key on both screens |
| Gateway abuse | Typed requests, two HTTPS hosts, no redirects, 16 KB cap |
| Malicious or tampered plugin | Signed packages (ECDSA P-256); every phone checks hash, signature and sandbox rules itself (no imports, memory cap) and asks its user, who confirms the publisher fingerprint. Plugins run in the WebView with no network or file access and a 10 s limit per task |
| Data left on phones | Workers delete results on JobDone and drop all queued work when the coordinator leaves; the app shows what each phone holds |

Design decisions and trade-offs are logged in [`docs/DECISIONS.md`](docs/DECISIONS.md).

## 4. Results

> **Rule for every number below:** "real" = measured on physical phones; "simulated" = `FakeNetwork` in virtual time
> (`env=fake`) or the in-app simulator (`env=sim`). Simulated numbers describe the model, not phones.
> Raw evidence: [`docs/spikes/RESULTS.md`](docs/spikes/RESULTS.md).

### Real phones (Pixel 8 · Galaxy M04 · Galaxy A31), final app, 1 Dec 2026

Release build. The Pixel 8 stayed on wireless adb throughout (a condition worth knowing: it destabilised Nearby in an early
spike run, though not in these). The A31's Wi-Fi signal was weak (−92 dBm). Medians of 3 runs unless noted.

| Use case | Fastest phone alone (Pixel 8) | Mesh of 3 (Pixel coordinates) | Speed-up |
|---|---|---|---|
| **Photo analysis**, 14 photos, on-device ML Kit | 3.6 s | **1.9 s** | **1.92×** |
| **Fractal**, Benchmark detail (64 tiles × 60k iterations) | 8.0 s | **6.4 s** | **1.26×** (best run 1.48×) |
| Same fractal vs a budget phone alone | M04 22.1 s · A31 21.0 s (1 run each) | 6.4 s | **3.5×** / **3.3×** |
| Fractal, light detail (144 tiles × 1.5k iterations) | 0.5 s | 1.6 s (M04 coordinating) | **0.34×: about 3× slower** |

- **Failure handling:** the A31 was switched to airplane mode during a photo job. All 14 photos were still analysed
  correctly, in 3.7 s. Its photos were copied to healthy phones when it went quiet (3 s), so the job finished **before** it
  was declared dead (5.1 s after it was last heard). It rejoined on its own when airplane mode went off.
- **Shared internet:** with the coordinator and the A31 offline, every weather request went through the Pixel
  (4 cities in 0.73 s median; 5 internet checks in 0.50 s). Only the Pixel advertised `fetch`, so no request went elsewhere.
- **Security on real Nearby:** a wrong pairing code was rejected 0.43 s after connecting; approval showed the same 4-digit
  code on both phones; key derivation took 84–123 ms on the budget phones.
- **The honest lesson:** offloading pays only when each task carries enough work. Light fractal tiles take milliseconds to
  compute but 100+ ms to cross the radio, so the mesh was slower; photos (~300 ms of ML each) and heavy tiles win. The
  simulated sweep below predicts the same.

From the spike (first engine, before the scheduling and security work): link round trip p50/p95 A31 96/331 ms,
Pixel 8 168/1467 ms; 1 MB throughput 1374 kB/s (A31), 513 kB/s (Pixel); 10-minute soak 0/466 pings lost; heartbeat detection
5.0 s vs ~48 s for Nearby's own disconnect.

Not yet run on the final app: RTT/throughput and the 10-minute soak.

### Simulated (`env=fake`)

**Scheduling fix** (fast phone + a 4× slower phone, 500 kB/s links; fastest phone alone = 9600 ms):

| Setup | Time |
|---|---|
| Old equal scheduling (reproduces the spike's slowdown) | 9817 ms (slower than alone) |
| Speed-aware + tail re-execution | 8230 ms |
| …and the coordinator computes too | 5006 ms (**1.92×**) |

**Scalability, 1–16 phones** (96 tasks, 700 kB/s links, coordinator computes too):

![Speed-up vs phones, simulated](docs/img/scalability.svg)

| Workload | 4 phones | 8 phones | 16 phones |
|---|---|---|---|
| Compute-heavy (4 KB in, 400 ms compute) | 3.9× | 7.7× | **14.8×** (93 % efficiency) |
| Balanced (32 KB in, 200 ms) | 3.8× | 5.0× | 4.8× |
| Data-heavy (64 KB in, 100 ms) | 2.0× | 1.8× | 1.6× |

What this shows: in a star, every task input leaves through the coordinator's single radio. Work that is heavy on
compute and light on data (fractal tiles, ML on downscaled photos) keeps scaling. Work that ships a lot of data per unit of
compute stops at the radio's limit. **Losing 2 of 8 phones mid-job** still gives the correct result, in 6.3 s instead of 5.0 s.
Regenerate the chart with `./gradlew :mesh-core:test --tests "*ScalabilityTest*"` and then `python tools/scalability_chart.py`.

**Security** (`SecurityTest`): nothing readable on the air during a job; any flipped byte rejected; every replayed or
reflected frame rejected; a wrong code is told once and stops retrying; a jittery phone that the old detector falsely
declared dead is kept, while a real death is still caught (5 s on a steady link, at most 10 s on a jittery one).

## 5. Build and run

**You need:** Windows, macOS or Linux; Flutter stable (built with 3.44.5); JDK 21 (Android Studio's bundled JBR works);
Android SDK 36; **2–4 Android 8+ phones with Google Play services** for the real mesh (an emulator is fine for the simulator).

```bash
# Engine tests (pure JVM, no device). Set JAVA_HOME to a JDK 21 first.
./gradlew :mesh-core:test

# Offline speech models for the live interpreter (once; ~80 MB, not committed)
python tools/fetch_models.py

# WebAssembly plugins bundled in the app (compiled from plugins/*/plugin.wat; not committed)
./gradlew :mesh-core:buildPlugins

# App
cd app
flutter analyze && flutter test
flutter build apk --release --split-per-abi   # one APK per CPU type, ~150 MB each
```

Install on every phone with `powershell -File tools/install_all.ps1` (it picks each phone's APK; most phones need
`app-arm64-v8a-release.apk`), then:

1. On every phone: open **DeviceMesh**, grant the Nearby permissions, and turn on Bluetooth and Wi-Fi (and Location on Android 12 and older).
2. On one phone: keep the random pairing code and tap **Start a mesh (coordinator)**.
3. On the others: type the coordinator's code and tap **Join a mesh (worker)**.
4. On the coordinator: check that the 4-digit code matches each phone, then tap **Approve**.
5. Pick a use case. To see failure handling, switch a worker to airplane mode mid-job.

No phones? Tap **Try the simulator** on a single device or emulator.

**Measuring:** `powershell -File tools/collect_logs.ps1` pulls the `BENCH` log lines from every phone and summarises them
(`tools/bench_summary.py`). Turn wireless adb **off** on any phone being measured: it destabilised Nearby in the spike.

## 6. Limitations and next steps

- **One coordinator, no re-election.** If the coordinator leaves, workers drop their work and wait; the job is lost. Next step: hand coordination to the most capable remaining phone.
- **Only the coordinator submits jobs.** A worker can't ask for weather itself yet.
- **Star topology bottleneck.** All task data goes through the coordinator's radio (see the scalability chart). Next step: make the scheduler cost-aware, keeping data-heavy tasks local when shipping them costs more than computing.
- **Battery isn't used in scheduling yet.** It's reported in every heartbeat but not weighed.
- **Short pairing codes can be brute-forced offline** by someone who records a join. A password-authenticated key exchange (e.g. SPAKE2) would fix it; approval limits the damage today.
- **Tested on 3 phones.** Larger meshes are simulated only. Simulator phones share one CPU, so their timings are illustrative.
- **Android only**, and needs Google Play services (Nearby). The universal APK is large (~108 MB) because ML Kit's models are bundled for offline use.
- Results live in memory on the coordinator; nothing is persisted.

## 7. Third-party technology and AI disclosure

Every library, API, model and service is listed with version, purpose and license in
[`docs/AI_DISCLOSURE.md`](docs/AI_DISCLOSURE.md). Main ones: Flutter, Kotlin + coroutines, Google Nearby Connections,
ML Kit (on-device image labelling and text recognition), Open-Meteo (weather data, CC BY 4.0), the JDK's `javax.crypto`.
AI-assisted development (Claude Code) was used and is disclosed there. All code was written during the hackathon.

## Repository layout

```
mesh-core/   pure Kotlin mesh engine + JVM tests (transport, protocol, security, coordinator, worker, jobs)
app/         Flutter app; native engine glue in app/android/app/src/main/kotlin/dev/snh26/devicemesh
tools/       adb helpers, log collection, benchmark summary, scalability chart
docs/        decisions, results (measured + simulated), plan, disclosure, submission checklist
```
