<p align="center"><img src="docs/logo.png" width="112" alt="PhoneNix logo: a phoenix drawn as a mesh of phones"></p>

<h1 align="center">PhoneNix</h1>
<p align="center"><b>Phones that rise together.</b> Nearby Android phones become one private, offline computer, and the
work survives when a phone (even the one in charge) goes down.</p>

**SNH'26 · App Development track · Problem statement SNH-AD-04 (DeviceMesh)**
Participant: _(name)_ · Registration ID: _(ID)_ · Demo video: _(link)_

PhoneNix lets a few Android phones in the same room form a temporary, encrypted mesh with no internet and no server.
Each phone says what it can do (CPU speed, camera, microphone, ML models, internet, mobile signal), the work is split
across them, and when a phone dies its work moves to the others. If the coordinating phone dies, the next phone in line
takes over and the job still finishes. That is the name: kill one, the rest rise.

The repository and code names keep the problem statement's name (`DeviceMesh`, package `dev.snh26.devicemesh`).
**PhoneNix** is the app's name.

**Contents:** [Problem](#1-the-problem) · [Expected outputs](#2-mapped-to-the-problem-statement) ·
[Features](#3-features) · [Screenshots](#screenshots) · [Architecture](#4-architecture) · [Results](#5-results) ·
[Build and run](#6-build-and-run) · [Limitations](#7-limitations-and-next-steps) · [Disclosure](#8-disclosure)

---

## 1. The problem

Every phone has a CPU, a camera, a microphone, ML accelerators and sometimes a network connection, but apps treat each
phone as an island. When five people are in a room (a field team, a classroom, a relief camp), four phones' spare
capacity is wasted, and the one phone with signal can't help the others. Heavy work either waits on one phone or goes
to a cloud server, which needs internet, costs data and sends private data away.

**Who it's for:** small groups that need compute or connectivity where there's little or none: disaster response,
field surveys, treks, classrooms and events. Old phones in a drawer become helpers instead of e-waste.

## 2. Mapped to the problem statement

| Expected output (SNH-AD-04) | How PhoneNix does it | Where | Tested by |
|---|---|---|---|
| **Multi-device discovery** | Google Nearby Connections (Bluetooth + Wi-Fi): a star around the coordinator. Join by **QR code** or by typing the pairing code; a **saved group** rejoins without a code. Workers rejoin on their own after a drop. Extended range (multi-hop) is implemented and tested in simulation (`env=fake`) | `engine/NearbyTransport.kt`, `Worker.kt`, `screens/scan_join_screen.dart` | `MeshJobTest` (rejoin, kill → revive), `join_qr_test` |
| **Capability exchange** | Every heartbeat carries cores, RAM, battery, camera/mic and the **task kinds the phone can run right now** (`fetch` only with working internet, `sms` only with mobile signal and the owner's OK, speech only once the model is loaded, video only with a Full HD hardware encoder, plugins only if installed) | `protocol/Protocol.kt`, `engine/Executors.kt` | `UseCaseTest`, `RelayTest`, `PluginMarketTest` |
| **Workload distribution** | Earliest-estimated-finish scheduling with each phone's **learned speed per task kind**. A 4× slower phone gets about 4× fewer tasks. The coordinator computes too. Pipelines give each stage to a phone that can run it. **"Why this phone?"** explains every decision | `Coordinator.kt` | `SchedulingTest`, `WhyTest`, `PipelineTest` |
| **Distributed execution** | Split work: **long-recording transcription**, **video re-encoding** (segments cut at keyframes, each on a phone's hardware encoder), photo batches, document pages, fractal tiles, photo analysis. Pipelines across phones, surveys (every phone answers for itself), sandboxed **WebAssembly plugins** shared over the mesh | `job/`, `plugin/`, `engine/` | `UseCaseTest`, `MediaJobsTest`, `SensingTest`, `PluginMarketTest` |
| **Device failure handling** | Adaptive heartbeat failure detector. Tail re-execution (an idle phone copies a slow or silent phone's task; the first result wins). Dead phones' tasks migrate. **Coordinator failover**: a line of succession, takeover in turn, finished results handed over, so nothing is computed twice | `Coordinator.kt`, `MeshNode.kt`, `Succession.kt` | `MeshJobTest`, `FailoverTest`, `ScalabilityTest` |
| **Result aggregation** | Results are idempotent by task id (retries and copies can't double-count) and assembled in order: fractal image, transcript, joined video, photo album with triage, searchable PDF, room snapshot, relay board | `Coordinator.kt`, `job/*` | `UseCaseTest` (tiled fractal == single render), `MediaJobsTest` |
| **Security controls** | Per-link **AES-256-GCM** from the pairing code, with replay protection. The coordinator **approves each phone** (a 4-digit code shown on both screens) and can **close the mesh for everyone**. Signed, sandboxed plugins. **Trust controls** on every phone. Faces blurred **before** a photo leaves the phone. Data minimisation | `security/`, `plugin/`, `Trust.kt`, `FaceBlur.kt` | `SecurityTest`, `TrustTest`, `PluginMarketTest`, `MeshControlTest` |

## 3. Features

Every feature is a small app of its own on the Home tab, with its result and its mesh stats on one screen.

### Work shared across the phones

| Feature | What it does |
|---|---|
| **Mesh fractal** | One image split into tiles and rendered by every phone at once. Each tile is outlined in the colour of the phone that drew it; faster phones get more tiles. Save the image to the gallery |
| **Transcribe** | A long recording (record one, or pick an audio or video file) becomes searchable text with timestamps, fully offline. Cut at quiet moments about every 30 s; each phone with the speech model transcribes some pieces, shown in its colour as they arrive. English or Hindi. Copy, share or send the text to the group |
| **Video shrink** | A phone video (up to 1080p and 100 MB) re-encoded much smaller to send over a weak network. Cut at keyframes, each phone re-encodes some segments with its hardware encoder, and this phone joins them with the original sound. Three quality presets. Play, save or share the result |
| **Photo shrink** | A batch of photos resized and recompressed across phones, one photo per task. Location and all other metadata are removed; faces can be blurred. Save to the gallery or send to the group |
| **Disaster photo triage** | Photos analysed across phones with on-device ML Kit (labels + text) and sorted urgent / high by rules you can read. Faces are pixelated **on the owner's phone** before sending. A report goes out through the share sheet |
| **Document scanner + searchable PDF** | A plugin that turns photos of pages into clean black-and-white scans: one page is cut into strips across phones, several pages go out page by page. Then each phone reads the text of one page with on-device ML Kit, and the pages become one PDF you can search, select and copy (an invisible text layer over each scan), plus a .txt |
| **Pipeline jobs** | Items flow through stages that need different abilities. Stages overlap across phones and can be pinned to one phone, with a fallback if it dies |

### Staying connected

| Feature | What it does |
|---|---|
| **Relay: one bar of signal** | A check-in or SOS from any phone goes out as a **real SMS** from whichever phone has mobile signal. If that phone loses signal, another one takes over. Each phone shows whether it can text; a test text checks the setup. The group's last positions are shared. Numbers and message text are never logged |
| **Shared internet** | One phone's connection serves the whole mesh: typed requests (e.g. weather) go out through the phone that has internet |
| **Offline group chat and files** | Messages, photos, videos and PDFs to the whole group, with no internet. A transcript or a shrunk video can be sent straight into the chat. A banner shows new messages on any screen |
| **Push-to-talk voice messages** | Hold the mic in the chat, speak, let go to send. Recording starts the moment the mic is pressed; small speech-quality files |
| **Synced speakers** | Every phone plays the same track at the same moment on a group clock learnt over the mesh, and nudges its speed every second to stay in step. Each phone shows how far it is from the plan. Built-in metronome or any audio file |

### The mesh itself

| Feature | What it does |
|---|---|
| **Join by QR code** | Scan the coordinator's code to join, or type the pairing code. Both phones show the same 4-digit code before the coordinator approves |
| **Saved groups** | The phone remembers its group: rejoin in one tap, or let spare phones on chargers **open straight into it**, a standing cluster from old phones |
| **Kill the coordinator** | Take the coordinating phone away: the next phone in line takes over, the others rejoin it, and finished results are handed on |
| **Mesh bar on every screen** | Pinned under each feature's title: the phones in the group and, for that feature's latest job, the live split by phone and the time. Tap it for the task chart |
| **Live task chart + "Why this phone?"** | Every task on a timeline per phone; tap one to see each phone's estimated finish time when the scheduler chose |
| **"This phone only" baseline** | Every job can run on this phone alone with the same code, so the mesh is always compared honestly. The screen keeps both times |
| **Plugin marketplace** | Signed WebAssembly plugins shared phone to phone, installed only with consent, run sandboxed (no network, no files, memory cap, time limit) and advertised as a new capability |
| **Sensing mesh** | A room snapshot (noise, light, motion, battery from every phone), a remote camera and a synchronised multi-phone capture. Only levels are kept, never audio |
| **Trust controls** | Battery floor, charging-only, CPU cap, thermal back-off, a "mesh is using your mic/camera" bar, a log of what ran on this phone, remove/ban a phone |
| **Mesh and Activity tabs** | The live graph of phones (role, status, tasks done) and a log of every event, exportable |
| **Extended range** | Phones out of the coordinator's radio range reach the group through the phones in between. Implemented and tested in simulation (`env=fake`) |
| **Simulator mode** | "Try the simulator" runs the same engine with virtual phones on one device, so the app can be explored without several phones. Every simulator screen carries a **SIMULATED** banner, and simulated phones never send real SMS |

Also: a three-step onboarding (permissions only when a feature needs them, Bluetooth and Wi-Fi, a phone name), a
foreground service that keeps the mesh alive with the screen off, dark and light themes, and a diagnostics screen.

### Screenshots

Taken on the Android emulator in simulator mode (virtual phones, `env=sim`), 5–6 Dec 2026.

| | | |
|---|---|---|
| ![Home](docs/img/screens/home_tiles.png) | ![Mesh tab](docs/img/screens/mesh_tab.jpg) | ![Mesh fractal](docs/img/screens/fractal.jpg) |
| **Home:** one tile per feature | **Mesh tab:** the phones and their roles | **Mesh fractal:** tiles in each phone's colour |
| ![Why this phone](docs/img/screens/why.jpg) | ![Transcribe](docs/img/screens/transcribe.jpg) | ![Photo shrink](docs/img/screens/shrink.jpg) |
| **Why this phone?** the scheduler explains itself | **Transcribe:** timestamped, searchable text | **Photo shrink:** a batch shrunk across phones |
| ![Relay](docs/img/screens/relay.jpg) | ![Group chat](docs/img/screens/chat.png) | ![Synced speakers](docs/img/screens/speakers.png) |
| **Relay:** SOS by SMS via any phone with signal | **Group chat:** messages and files, no internet | **Synced speakers:** player error against the plan |
| ![Searchable PDF](docs/img/screens/docscan_pdf.png) | ![Search in the PDF](docs/img/screens/pdf_search.png) | ![Saved group](docs/img/screens/saved_group.png) |
| **Scanner:** pages read across phones, one searchable PDF | **The PDF:** searching finds words in the handwriting | **Saved group:** rejoin in one tap |
| ![Extended range](docs/img/screens/mesh_reach.png) | | |
| **Extended range (simulated):** a phone reached through another | | |

## 4. Architecture

```mermaid
flowchart LR
  subgraph Phone["Each Android phone"]
    UI["Flutter UI<br/>onboarding · Home · Mesh · Activity · Settings<br/>feature screens · simulator"]
    subgraph Native["Kotlin, in a foreground service"]
      ME["MeshEngine<br/>session · executors · trust · events"]
      subgraph Core["mesh-core (pure Kotlin, no Android imports)"]
        NODE["MeshNode<br/>worker ⇄ coordinator<br/>failover · succession"]
        CO["Coordinator<br/>registry · scheduler · pipelines<br/>failure detector · migration<br/>aggregation · relay outbox"]
        WO["Worker<br/>handshake · heartbeats · execute"]
        SEC["SecureLink<br/>AES-GCM · replay window"]
        PL["Plugins<br/>signature · sandbox rules"]
        HOP["Multi-hop<br/>HopRouter · HopLinks<br/>flooding · dedupe · hop limit"]
        CLK["SpeakerClock<br/>group clock · play plan"]
        TR["Transport interface"]
      end
      EX["Executors<br/>fractal · ML Kit · Vosk · media codecs<br/>sensors · CameraX · HTTPS gateway<br/>WebView WebAssembly"]
      RR["RelayRadio<br/>SMS · service state · location"]
      GC["GroupChat · SpeakerPlayer<br/>files · MediaPlayer"]
      NT["NearbyTransport<br/>(Nearby Connections)"]
    end
  end
  UI -- "MethodChannel (commands)" --> ME
  ME -- "EventChannel (state 2 Hz, job events)" --> UI
  ME --> NODE
  NODE --> CO
  NODE --> WO
  CO --> SEC
  WO --> SEC
  SEC --> TR
  TR --> NT
  ME --> EX
  ME --> RR
  WO --> PL
  NODE --> HOP
  HOP --> CLK
  HOP --> SEC
  ME --> GC
  NT -. "Bluetooth / Wi-Fi, encrypted frames<br/>star + hop links" .- Other["Other phones"]
  TR -. "tests + simulator" .-> FN["FakeNetwork<br/>(virtual time)"]
```

- **Flutter** draws all the UI and talks to the native engine over one MethodChannel (commands) and EventChannels
  (a state snapshot twice a second, and per-task job events).
- **mesh-core** holds all the mesh logic in pure Kotlin with no Android imports. It is tested on the JVM against a
  deterministic `FakeNetwork` in virtual time, so a 10-second failover test runs in milliseconds. The same code runs over
  Nearby on phones, over `FakeNetwork` in tests, and in the in-app simulator.
- **Multi-hop** (extended range): group packets (chat, files, Relay SOS, presence, the speaker clock) are flooded phone
  to phone with a unique id, a hop limit and the path so far, over the coordinator links and over extra hop links
  between phones, each keyed from the pairing code. Work stays on the coordinator's links.
- **MeshNode** lets every phone switch roles: a worker that finds the coordinator gone and is next in line becomes the
  coordinator on the same radio link.

### A job, end to end

```mermaid
sequenceDiagram
  participant C as Coordinator
  participant W as Worker
  W->>C: Nearby connect (QR code or typed pairing code)
  C->>W: OFFER (session salt, nonce)
  W->>C: JOIN (nonce + encrypted Hello with capabilities)
  Note over C: wrong code → can't decrypt → "wrong pairing code", disconnect
  C-->>C: user taps Approve (4-digit code shown on both phones)
  C->>W: Welcome
  loop every 1 s
    W->>C: Heartbeat (capabilities, battery, task kinds, paused?)
    C->>W: Roster (line of succession, doubles as the coordinator's heartbeat)
  end
  C->>W: TaskAssign (kind, input bytes)
  W->>C: TaskResult (output, compute ms)
  Note over C: learns W's speed; next tasks go to whoever finishes earliest
  Note over C,W: W silent → SUSPECT: copy its task to an idle phone<br/>silent 5 s → DEAD: migrate its remaining tasks
  Note over W: Coordinator silent 5 s → first in line takes over after a 3 s grace,<br/>others rejoin it, held results are handed over
  C->>W: JobDone → W deletes cached results
```

### Security and privacy

| Threat | Control |
|---|---|
| Eavesdropping | Every frame is AES-256-GCM encrypted. The link key comes from the pairing code (PBKDF2, random salt per session) and both phones' random nonces, so it is unique per link |
| Tampering / forged messages | GCM authentication tag; any flipped byte is rejected |
| Replay, reflection, cross-link replay | Sequence numbers in the nonce plus a 64-frame replay window per link; a direction byte; per-link keys |
| Stranger with the code | The coordinator approves each phone, comparing a 4-digit code derived from the link key on both screens. Removed phones stay banned, even after a failover |
| Malicious or tampered plugin | Signed packages (ECDSA P-256); every phone checks hash, signature and sandbox rules itself (no imports, memory cap) and asks its user, who confirms the publisher. Runs in the WebView with no network or file access and a time limit |
| Faces in shared photos | Pixelated on the phone that took them, before anything goes on the radio. If detection fails, nothing is sent |
| Phone numbers and positions (Relay) | The number goes only to the phone that sends the SMS; it is never broadcast, shown or logged. Positions stay in the group, in memory, for the session |
| Gateway abuse | Typed requests, allow-listed HTTPS hosts, no redirects, size cap |
| A phone working against its owner's wishes | Trust controls are checked on the phone itself; the coordinator only sees "paused" and the reason |
| Data left on phones | Workers delete results on JobDone and drop queued work when the coordinator leaves |
| Outsiders on hop links (extended range) | Each hop link derives its own AES-GCM key from the pairing code and both phones' nonces, and counts only after the other phone's sealed hello decrypts. A wrong code gets no link and hears nothing |
| Saved group code | Kept only in the app's private storage, never logged or sent; the screen shows the last two digits; one tap to forget |

## 5. Results

> **Rule for every number below:** "real" = measured on physical phones; "simulated" = `FakeNetwork` in virtual time
> (`env=fake`) or the in-app simulator (`env=sim`). Simulated numbers describe the model, not phones. Every number was
> measured; none are estimated.

### Real phones (Pixel 8 · Galaxy M04 · Galaxy A31)

**Conditions:** release builds. The Pixel 8 was on wireless adb in every run (the A31 too on 4 Dec). The A31's Wi-Fi signal
was weak (−92 dBm) on 1 Dec. Medians of 3 runs unless noted.

| Use case (1 Dec) | Fastest phone alone (Pixel 8) | Mesh of 3 (Pixel coordinates) | Speed-up |
|---|---|---|---|
| **Photo analysis**, 14 photos, on-device ML Kit | 3.6 s | **1.9 s** | **1.92×** |
| **Fractal**, Benchmark detail (64 tiles × 60k iterations) | 8.0 s | **6.4 s** | **1.26×** (best run 1.48×) |
| Same fractal vs a budget phone alone | M04 22.1 s · A31 21.0 s (1 run each) | 6.4 s | **3.5×** / **3.3×** |
| Fractal, light detail (144 tiles × 1.5k iterations) | 0.5 s | 1.6 s (M04 coordinating) | **0.34×: about 3× slower** |

- **Kill the coordinator (4 Dec, 2 runs):** the Pixel was coordinating and was taken off the mesh. Both times the A31
  took over and the M04 rejoined it with no approval tap, **5.8 s and 6.9 s** after it noticed the coordinator was gone.
- **A worker dies mid-job (1 Dec):** the A31 was switched to airplane mode during a photo job. All 14 photos were still
  analysed correctly, in 3.7 s. Its photos had been copied to healthy phones when it went quiet, so the job finished
  **before** it was declared dead (5.1 s after it was last heard).
- **Plugins (4 Dec):** a WebAssembly tile took 23 ms (M04) and 15 ms (A31) in the WebView, against 17 ms and 16 ms for
  built-in Kotlin, with byte-identical output. A never-ending plugin was stopped after 2.0 s and the app survived.
- **Shared internet (1 Dec):** with the coordinator and the A31 offline, every weather request went through the Pixel
  (4 cities in 0.73 s median).
- **Security on real Nearby (1 Dec):** a wrong pairing code was rejected 0.43 s after connecting; approval showed the same
  4-digit code on both phones.
- **The honest lesson:** offloading pays only when each task carries enough work. Light fractal tiles take milliseconds
  to compute but 100+ ms to cross the radio, so the mesh was slower; photos (~300 ms of ML each) and heavy tiles win.
  The simulated sweep below predicts the same.

**Not yet measured on real phones:** Transcribe, Video shrink, Photo shrink and push-to-talk (built 6–8 Dec; tested in
the simulator), photo triage with a real face, sensing and synced capture, Relay with real SMS.

### Simulated (`env=fake` / `env=sim`)

**Scheduling** (fast phone + a 4× slower phone, 500 kB/s links; fastest phone alone = 9600 ms):

| Setup | Time |
|---|---|
| Old equal scheduling (reproduces the spike's real slowdown) | 9817 ms (slower than alone) |
| Speed-aware + tail re-execution | 8230 ms |
| …and the coordinator computes too | 5006 ms (**1.92×**) |

**Scalability, 1–16 phones** (96 tasks, 700 kB/s links, coordinator computes too):

![Speed-up vs phones, simulated](docs/img/scalability.svg)

| Workload | 4 phones | 8 phones | 16 phones |
|---|---|---|---|
| Compute-heavy (4 KB in, 400 ms compute) | 3.9× | 7.7× | **14.8×** (93 % efficiency) |
| Balanced (32 KB in, 200 ms) | 3.8× | 5.0× | 4.8× |
| Data-heavy (64 KB in, 100 ms) | 2.0× | 1.8× | 1.6× |

In a star, every task input leaves through the coordinator's single radio. Work that is heavy on compute and light on
data keeps scaling; work that ships a lot of data per unit of compute stops at the radio's limit. **Losing 2 of 8 phones
mid-job** still gives the correct result, in 6.3 s instead of 5.0 s.

**Failover** (`env=fake`, 3 workers): coordinator killed → new coordinator with every phone back in **8.2 s** (5 s detection
+ 3 s grace + rejoin). A 24-tile job killed at 12/24 finished correctly, and the survivors computed exactly 24 tiles.

**Relay** (`env=fake`): a check-in from a phone with no signal went out via the only phone with signal, with handover
when that phone lost signal or vanished. **Simulator** (`env=sim`): an SOS waited while no phone had signal and went out
as soon as one did.

**Security** (`SecurityTest`): nothing readable on the air during a job; any flipped byte rejected; every replayed or
reflected frame rejected; a wrong code is told once and stops retrying; a jittery phone that a fixed detector would falsely
declare dead is kept, while a real death is still caught.

**Multi-hop** (`env=fake`, `HopTest`): a phone out of the coordinator's range chatted both ways in **2 hops** through the
phone in between, and its SOS reached the group's outbox; a message walked a line of 4 phones one hop at a time; a loop
delivered once; a phone with the wrong pairing code got no link and heard nothing. Control: without extended range the
far phone is unreachable.

**Synced speakers** (`env=fake`, `SpeakerTest`): with phone clocks up to 412 s apart and 40 ± 10 ms links, every phone,
including one 2 hops away, estimated the coordinator's clock within its stated error bound (and within 25 ms).
On the emulator (`env=sim`, the coordinator's own player against the plan) the metronome started 233 ms behind
(the player's start-up delay), was within 40 ms after about 5 s by nudging its speed, and then stayed within ±20 ms with no seeks.

**Searchable PDF** (`env=fake`, `OcrTest`): pages are read in parallel only by phones with the text model and come back in order.

**Tests:** 159 engine tests (JVM) and 76 Dart tests, all passing.

## 6. Build and run

**You need:** Windows, macOS or Linux; Flutter stable (built with 3.44.5); JDK 21 (Android Studio's bundled JBR works);
Android SDK 36; **2–4 Android 8+ phones with Google Play services** for a real mesh (an emulator is fine for the simulator).
For Relay: at least one phone with a SIM that can send SMS (normal SMS charges apply).

```bash
# Engine tests (pure JVM, no device). Set JAVA_HOME to a JDK 21 first.
./gradlew :mesh-core:test

# Offline speech models for Transcribe (once; ~86 MB, not committed)
python tools/fetch_models.py

# WebAssembly plugins bundled in the app (compiled from plugins/*/plugin.wat; not committed)
./gradlew :mesh-core:buildPlugins

# App
cd app
flutter analyze && flutter test
flutter build apk --release --split-per-abi   # one APK per CPU type, ~150–165 MB each
```

Install on every phone with `powershell -File tools/install_all.ps1` (it picks each phone's APK; most phones need
`app-arm64-v8a-release.apk`). Then:

1. On every phone: open **PhoneNix**, go through the three welcome steps (permissions, Bluetooth, Wi-Fi, a name).
2. On one phone: tap **Start a mesh**. Its Mesh tab shows a QR code and the pairing code.
3. On the others: tap **Scan QR** (or **Enter code**).
4. On the coordinator: check that the 4-digit code matches each phone, then tap **Approve**.
5. Pick something from Home. To see failure handling, switch any phone (even the coordinator) to airplane mode mid-job.

No phones? Tap **Try the simulator** on a single device or emulator.

**Measuring:** `powershell -File tools/collect_logs.ps1` pulls the `BENCH` log lines from every phone and summarises
them (`tools/bench_summary.py`). Note whether any phone is on wireless adb: in the spike it once destabilised Nearby.

**Launcher icon:** `python tools/make_icon.py` renders every icon size from the same geometry as the in-app logo.

## 7. Limitations and next steps

- **A job lives on the phone that started it.** If that phone leaves mid-job, the job stops (the mesh itself keeps
  going under the next coordinator). Start jobs on a worker when you plan to take the coordinator away.
- **Split brain.** If the mesh is split for longer than the 3 s grace period, each side gets its own coordinator, and they
  don't merge back.
- **Star topology bottleneck.** All task data goes through the coordinator's radio (see the scalability chart). Big
  files, like a long video, can be faster on one phone than shipped over the radio, and the "this phone only" comparison
  shows it. Next step: a cost-aware scheduler that keeps data-heavy tasks local when shipping them costs more than computing.
- **One job at a time** per mesh. Relay messages have their own outbox and don't wait.
- **Relay is at-least-once.** A phone that sends an SMS and vanishes before confirming may cause a second SMS, which is
  better than a lost SOS. "Sent" means handed to the network, not delivered.
- **Short pairing codes can be brute-forced offline** by someone who records a join. A password-authenticated key
  exchange (e.g. SPAKE2) would fix it; approval limits the damage today.
- **Tested on 3 phones.** Larger meshes are simulated only. Simulator phones share one CPU, so their timings are illustrative.
- **Android only**, needs Google Play services (Nearby), and the APKs are large (~150–165 MB per CPU type) because the
  speech and ML models are bundled for offline use. Small offline speech models limit transcription accuracy.
- Results live in memory; only the last group's settings are kept between sessions (to rejoin it).
- **Synced speakers** measure each player's position against the plan; each phone's speaker output delay is not included
  (Android does not report it reliably).

## 8. Disclosure

Every library, API, model, font, dataset and tool is listed with version, purpose and license in
[`docs/DISCLOSURE.md`](docs/DISCLOSURE.md). The main ones: Flutter; Kotlin + coroutines; Google Nearby Connections;
ML Kit (image labelling, text recognition, face detection, barcode scanning); Vosk with its small Hindi and English
models; Android media codecs; Chicory and the Android WebView (WebAssembly); CameraX; Open-Meteo (CC BY 4.0); the
Manrope and Roboto Mono fonts (SIL OFL). AI tools: Claude Code, and AI image generation. All project code was written
during the hackathon (from 1 Dec 2026).

The submission deck is in [`docs/deck/`](docs/deck/) (PowerPoint and PDF).

## Repository layout

```
mesh-core/   pure Kotlin mesh engine + JVM tests (transport, protocol, security, coordinator, worker, failover,
             pipelines, media jobs, plugins, trust, relay, multi-hop, speakers)
app/         Flutter app; native engine glue in app/android/app/src/main/kotlin/dev/snh26/devicemesh
plugins/     WebAssembly plugin sources (.wat)
tools/       install and log helpers, benchmark summary, scalability chart, icon renderer, deck generator
docs/        disclosure, submission deck, logo, screenshots
```
