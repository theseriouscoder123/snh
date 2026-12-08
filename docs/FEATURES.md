# PhoneNix features in detail

This file explains every feature of PhoneNix: **what it is**, **what it does for the user**, and **how it is
implemented**. For a short overview, see the [README](../README.md#3-features).

Some ideas come up again and again below:

- **Coordinator and workers.** One phone starts the mesh and becomes the *coordinator*. The phones that join are
  *workers*. The coordinator also does work itself.
- **Task kinds.** Each piece of work has a kind (for example `mandelbrot`, `fetch`, `sms`, `transcribe-en`). Every phone
  tells the coordinator, in every heartbeat, which kinds it can run *right now*. The coordinator only sends a task to a
  phone that has advertised its kind.
- **mesh-core vs the app.** All mesh logic (protocol, security, scheduling, failure handling, job splitting and
  assembly) is in `mesh-core/`, which is pure Kotlin with no Android imports, so it is tested on a computer against a
  simulated network (`FakeNetwork`). The Android code in `app/android/.../engine/` only does what needs the phone:
  radios, ML models, codecs, camera, sensors and SMS. The Flutter code in `app/lib/` draws the screens.
- **Bridge.** Flutter sends commands to the native engine over a MethodChannel (`dev.snh26.devicemesh/engine`). The
  engine sends back a state snapshot twice a second and per-task job events over EventChannels.

---

## Contents

**The mesh:** [Discovery and joining](#1-discovery-and-joining-qr-code-pairing-code-approval) ·
[Capability exchange](#2-capability-exchange) · [Scheduling](#3-scheduling-who-gets-which-task) ·
[Failure handling](#4-failure-handling-a-worker-leaves) · [Coordinator failover](#5-coordinator-failover-kill-the-coordinator) ·
[Result aggregation](#6-result-aggregation) · [Security](#7-security) · [Saved groups](#8-saved-groups)

**Work shared across phones:** [Mesh fractal](#9-mesh-fractal) · [Transcribe](#10-transcribe) ·
[Video shrink](#11-video-shrink) · [Photo shrink](#12-photo-shrink) · [Disaster photo triage](#13-disaster-photo-triage) ·
[Document scanner and searchable PDF](#14-document-scanner-and-searchable-pdf) · [Pipeline jobs](#15-pipeline-jobs) ·
[Plugin marketplace](#16-plugin-marketplace)

**Staying connected:** [Relay](#17-relay-one-bar-of-signal) · [Shared internet](#18-shared-internet) ·
[Group chat and files](#19-offline-group-chat-and-files) · [Push-to-talk](#20-push-to-talk-voice-messages) ·
[Synced speakers](#21-synced-speakers) · [Sensing mesh](#22-sensing-mesh)

**Seeing and controlling the mesh:** [Mesh bar](#23-mesh-bar-on-every-screen) ·
[Task chart and "Why this phone?"](#24-live-task-chart-and-why-this-phone) ·
["This phone only" baseline](#25-this-phone-only-baseline) · [Trust controls](#26-trust-controls) ·
[Mesh and Activity tabs](#27-mesh-and-activity-tabs) · [Extended range](#28-extended-range-multi-hop) ·
[Simulator mode](#29-simulator-mode) · [App shell](#30-onboarding-foreground-service-and-themes)

---

# The mesh

## 1. Discovery and joining (QR code, pairing code, approval)

**What it is.** The way phones find each other and form a group, with no internet and no server.

**What it does.** One phone taps **Start a mesh**. Its Mesh tab shows a QR code and a pairing code. Other phones tap
**Scan QR** (or **Enter code**). Both phones then show the same 4-digit verification code. The coordinator's owner checks
the codes match and taps **Approve**. The phone is now in the mesh.

**How it is implemented.**
- **Radio:** Google **Nearby Connections** (Bluetooth and Wi-Fi) in a star around the coordinator
  (`engine/NearbyTransport.kt`). The coordinator advertises and workers discover it.
- **Transport interface:** mesh-core talks to a small `Transport` interface (`transport/Transport.kt`), so the same
  logic runs over Nearby on phones and over `FakeNetwork` in tests and in the simulator. Large messages are split into
  frames and put back together (`transport/Fragmentation.kt`), and several logical channels share one link
  (`transport/LinkMux.kt`).
- **Handshake** (`protocol/Protocol.kt`, `Worker.kt`, `Coordinator.kt`):
  1. The coordinator sends an `OFFER` with a random session salt and a nonce.
  2. The worker answers with `JOIN`: its own nonce plus an encrypted *Hello* listing its capabilities.
  3. Wrong pairing code means the coordinator cannot decrypt the Hello. The worker is told "wrong pairing code" once
     and disconnected.
  4. The 4-digit code shown on both screens is derived from the link key, so it only matches if both phones hold the
     same key. That is what the owner compares before tapping Approve.
- **Rejoining:** a worker that loses the link reconnects on its own and is let back in without another approval.
- **QR scanning:** ML Kit barcode scanning with CameraX (`screens/scan_join_screen.dart`).

## 2. Capability exchange

**What it is.** Every phone keeps telling the coordinator what it is able to do.

**What it does.** The coordinator always knows which phone can do what, so a task is never sent to a phone that
can't run it. For example, internet requests only go to a phone that is online.

**How it is implemented.**
- Every worker sends a **heartbeat** once a second (`Worker.kt`). It carries CPU cores, RAM, battery, whether it is
  charging, camera and microphone, and the **task kinds it can run right now** (`engine/Executors.kt` builds that list).
- Kinds are advertised only when they really work:
  - `fetch` only with working internet;
  - `sms` only with mobile signal and the owner's permission;
  - speech kinds only once the speech model is loaded;
  - video only if the phone has a Full HD hardware encoder;
  - plugin kinds only if the plugin is installed.
- If the owner's trust controls pause the phone, the heartbeat says "paused" plus the reason, and the coordinator stops
  sending it work.

## 3. Scheduling (who gets which task)

**What it is.** The coordinator's choice of which phone gets each task.

**What it does.** Faster phones get more work and slower phones less, so the whole job finishes as early as possible.
The coordinator works too.

**How it is implemented** (`Coordinator.kt`).
- **Earliest estimated finish:** for each task, the coordinator estimates when every capable phone would finish it.
  That estimate counts the work already queued on the phone, its learned speed for that task kind, and the time to
  send the input over the radio. The task goes to the phone with the earliest estimate.
- **Learned speed per kind:** after each result, the coordinator updates that phone's speed from the reported compute
  time. A phone that is four times slower ends up with about four times fewer tasks.
- **Tail re-execution:** near the end of a job, an idle phone may run a copy of a task that is slow or whose phone has
  gone quiet. The first result to arrive wins and the other is ignored.
- **Waiting:** if no phone can run a task (for example, while the speech models are still loading), the task waits
  instead of failing, and goes out once a capable phone appears.
- Tested by `SchedulingTest`.

## 4. Failure handling (a worker leaves)

**What it is.** How the mesh notices a phone has gone and recovers its work.

**What it does.** If a worker dies, walks away or loses its radio mid-job, its unfinished work moves to the other
phones and the job still finishes correctly.

**How it is implemented** (`Coordinator.kt`).
- **Adaptive failure detector:** the coordinator tracks how regularly each phone's heartbeats arrive. A phone with an
  unsteady link is not declared dead too early, and a real death is still caught. Tested in `SecurityTest` and
  `MeshJobTest`.
- **Two stages:**
  - **SUSPECT:** a phone that has gone quiet has its running task copied to an idle phone.
  - **DEAD:** a phone silent for 5 s has all its remaining tasks moved to the other phones.
- **No double counting:** results are stored by task id, so a late result from a phone thought dead is simply ignored.
- Tested by `MeshJobTest`, which kills a worker and later revives it.

## 5. Coordinator failover (kill the coordinator)

**What it is.** The mesh survives losing the phone in charge. That is where the name PhoneNix comes from: kill one, the
rest rise.

**What it does.** If the coordinating phone disappears, the next phone in line becomes the coordinator. The other
phones rejoin it on their own (no approval tap), and the group carries on.

**How it is implemented.**
- **Line of succession** (`Succession.kt`): the coordinator regularly sends every phone a *Roster*, the ordered list of
  phones that would take over. The Roster also acts as the coordinator's heartbeat.
- **Taking over** (`MeshNode.kt`): every phone runs a `MeshNode` that can switch between worker and coordinator on the
  same radio link.
  - If the coordinator is silent for 5 s, the first phone in line waits a 3 s grace period, then becomes coordinator.
  - The others reconnect to it.
  - If the first in line is also gone, the next one takes over in turn.
- **Nothing computed twice:** results that workers were holding are handed to the new coordinator, so finished work is
  not redone. Phones the old coordinator had banned stay banned.
- Tested by `FailoverTest`, which kills the coordinator mid-job and checks that exactly the right number of tiles was
  computed.

## 6. Result aggregation

**What it is.** Putting the pieces back together into one result.

**What it does.** Whichever phone computed each piece, the user gets one complete result in the right order: an image,
a transcript, a video, an album, a PDF.

**How it is implemented.**
- Every job is a `MeshJob` (`job/MeshJob.kt`): a list of task inputs plus a way to combine the outputs.
- Results are kept by task id, so retries and copies can't be counted twice, and are combined in task order.
- Each feature has its own assembler in `mesh-core/job/`: tiles into an image (`TileJob.kt`, `Mandelbrot.kt`), audio
  pieces into a timed transcript and video segments into one file (`MediaJobs.kt`), pages into a PDF (`DocScan.kt`,
  `Ocr.kt`).
- `UseCaseTest` checks that a tiled fractal rendered by the mesh is byte-identical to one rendered on a single phone.
- When a job finishes, workers delete their cached results.

## 7. Security

**What it is.** Encryption, approval and data protection, built into every link.

**What it does.** Nobody nearby can read or fake mesh traffic, only approved phones can join, and each owner decides
what their phone takes part in.

**How it is implemented** (`security/Security.kt`).
- **Per-link encryption:** every frame is encrypted with **AES-256-GCM**. The key comes from the pairing code (PBKDF2
  with a random salt per session) mixed with both phones' random nonces, so every link has its own key.
- **Tamper and replay protection:**
  - the GCM authentication tag rejects any flipped byte;
  - sequence numbers in the nonce and a 64-frame replay window reject replayed frames;
  - a direction byte rejects frames reflected back to their sender.
- **Approval:** the coordinator approves each phone after comparing the 4-digit code. It can remove or ban a phone,
  or close the mesh for everyone.
- **Plugins:** packages are signed (see [Plugin marketplace](#16-plugin-marketplace)).
- **Privacy:**
  - faces are blurred on the phone that took the photo (see [Photo triage](#13-disaster-photo-triage));
  - Relay phone numbers are never logged;
  - workers keep no results after a job.
- Tested by `SecurityTest`: nothing readable on the air, flipped bytes rejected, replayed or reflected frames rejected,
  and a wrong code told once.

## 8. Saved groups

**What it is.** The phone remembers the last group it was in.

**What it does.** Next time, it rejoins with one tap. Spare phones on chargers can be set to **open straight into the
group**, so a drawer of old phones becomes a standing cluster.

**How it is implemented.**
- The group name and pairing code are kept only in the app's private storage. They are never logged or sent, and the
  screen shows only the last two digits of the code.
- "Open straight into this group" starts the mesh session when the app launches.
- One tap forgets the group.

---

# Work shared across the phones

## 9. Mesh fractal

**What it is.** A demo of shared computing: one image rendered by every phone.

**What it does.** A fractal is split into tiles. Each tile is computed by some phone and outlined in that phone's
colour, so you can see who did what. Faster phones get more tiles. You can choose the detail level and save the image
to the gallery.

**How it is implemented.**
- `job/Mandelbrot.kt` cuts the image into tiles. Each tile is one task of kind `mandelbrot`, and the result is the
  tile's pixels.
- The scheduler spreads the tiles; the assembler puts them back in place.
- A heavy detail level is where the mesh clearly wins. At a light level, tiles cross the radio slower than they
  compute, and the app shows that honestly (see the README's results).

## 10. Transcribe

**What it is.** Turning a long recording into searchable text, fully offline.

**What it does.**
- Record audio, or pick an audio or video file, then choose English or Hindi.
- The recording is cut into pieces and every phone with the speech model transcribes some of them. Pieces appear
  coloured by the phone that heard them, then the full text with timestamps.
- You can search, copy, share, or send the text to the group chat.

**How it is implemented.**
- **Cutting** (`engine/MediaWork.kt`): the audio is decoded with Android's media codecs and cut at quiet moments,
  about every 30 s, so words are not split.
- **Recognition** (`engine/Speech.kt`): **Vosk** with its small offline English and Hindi models. A phone advertises
  `transcribe-en` / `transcribe-hi` only once the model is loaded, which takes about 10 s after the app opens.
- **Assembly** (`job/MediaJobs.kt`): pieces are put back in order, with each piece's start time added to its word
  timings.

## 11. Video shrink

**What it is.** Making a phone video much smaller, so it can be sent over a weak network.

**What it does.** Pick a video (up to 1080p and 100 MB) and a quality preset. Each phone re-encodes some segments, then
this phone joins them with the original sound. You can play, save or share the result.

**How it is implemented** (`engine/MediaWork.kt`, `job/MediaJobs.kt`).
1. **Cut at keyframes:** Android's `MediaExtractor` reads the video and cuts it at keyframes, so each segment can be
   decoded on its own.
2. **Re-encode:** each segment is a task. The phone decodes it and re-encodes it with its **hardware encoder**
   (`MediaCodec`) at a lower bitrate. Only phones with a Full HD hardware encoder advertise this task kind.
3. **Join:** `MediaMuxer` joins the segments in order and copies the original audio track without re-encoding it.

The whole video is held in memory during the job, so the app asks Android for a large heap. Videos over 100 MB are
refused with a clear message (`VideoShrink.MAX_MB`).

## 12. Photo shrink

**What it is.** Resizing and recompressing a batch of photos across the phones.

**What it does.** Pick photos, a maximum size and a quality. Each photo is one task. Location and all other metadata
are removed, and faces can be blurred. You can save the results to the gallery or send them to the group.

**How it is implemented.** Each task decodes one photo, scales it, optionally blurs faces (`engine/FaceBlur.kt`) and
re-encodes it as JPEG. Writing a fresh JPEG from pixels drops all EXIF data, including location.

## 13. Disaster photo triage

**What it is.** Sorting photos by urgency for a relief team with no network.

**What it does.** Photos are analysed across the phones and sorted into urgent, high and other, by rules you can read
(for example, a sign with the words "road closed"). Each photo shows its labels and the text found in it. A report
can be shared.

**How it is implemented.**
- **Analysis:** on-device **ML Kit** image labelling and text recognition (`job/PhotoAnalysis.kt`, executors in the
  engine).
- **Rules:** `job/Triage.kt` scores each photo from its labels and text with plain keyword rules, not a black-box
  model.
- **Faces blurred first:** with **Blur faces** on, ML Kit face detection runs on the owner's phone and faces are
  pixelated **before** the photo is sent over the radio (`engine/FaceBlur.kt`). If face detection fails, the photo is
  not sent.

## 14. Document scanner and searchable PDF

**What it is.** A plugin that turns photos of pages into clean scans and one searchable PDF.

**What it does.** Pick or take photos of pages. They become black-and-white scans. Then the text of each page is read,
and you get one PDF you can search, select and copy from, plus a .txt file.

**How it is implemented.**
- **Cleaning** (`job/DocScan.kt`): the work runs inside the Document scanner **WebAssembly plugin** (see the next
  sections). One page is cut into strips across the phones; several pages go out page by page.
- **Reading** (`job/Ocr.kt`): each phone with the text model reads one page with ML Kit text recognition. Pages come
  back in order.
- **PDF** (`engine/DocPdf.kt`): Android's `PdfDocument` draws each scan with an invisible text layer placed over the
  words, which is what makes the PDF searchable.

## 15. Pipeline jobs

**What it is.** Jobs whose items pass through several steps that need different abilities.

**What it does.** Each item flows through stages. Each stage runs on a phone that can do it, and stages overlap across
phones so all of them stay busy. A stage can be pinned to one phone, with a fallback if that phone dies.

**How it is implemented.** `job/Pipeline.kt` describes the stages and their task kinds. The coordinator sends each
item to the next stage as soon as the previous one finishes. Tested by `PipelineTest`.

## 16. Plugin marketplace

**What it is.** New abilities that travel from phone to phone, safely.

**What it does.** A phone shares a plugin (for example the Document scanner) with the mesh. Each owner sees who
published it and decides whether to install it. Once installed, the phone advertises the plugin's task kind and the
scheduler can use it.

**How it is implemented.**
- **Package** (`plugin/PluginPackage.kt`): a WebAssembly module plus a manifest, signed with **ECDSA P-256**.
- **Checks on every phone** (`plugin/PluginShelf.kt`, `plugin/WasmPlugin.kt`): the hash, the signature and the sandbox
  rules (no imports, a memory cap), then the owner's consent, showing who published it.
- **Running** (`engine/Plugins.kt`): in the Android **WebView**'s WebAssembly engine, with no network or file access
  and a time limit. A never-ending plugin is stopped and the app keeps running.
- **Bundled plugins:** sources are in `plugins/*/plugin.wat` and are compiled by `./gradlew :mesh-core:buildPlugins`.
- Tested by `PluginMarketTest`.

---

# Staying connected

## 17. Relay: one bar of signal

**What it is.** SOS and check-ins by SMS, sent from whichever phone in the group has mobile signal.

**What it does.**
- Any phone, even one with no signal, writes a check-in or SOS. It goes out as a **real SMS** from a phone that has
  signal.
- If that phone loses signal or leaves, another one takes over.
- Each phone shows whether it can send texts, and a test text checks the setup. The group's last positions are shared.

**How it is implemented.**
- **Outbox** (`relay/Relay.kt`, mesh-core): decides which phone sends each message, retries and hands over. Messages
  have their own outbox, so they don't wait for other jobs.
- **Radio** (`engine/RelayRadio.kt`):
  - It watches the mobile service state of the SIM that texts go out on: the default SMS SIM, or else the default SIM.
    This matters on dual-SIM phones.
  - It sends with Android's `SmsManager` and waits for the "sent" report.
  - It gets a position for check-ins.
- **Advertising:** a phone offers the `sms` kind only when its owner allows it, the SMS permission is granted, and it
  has signal.
- **Privacy:** the number goes only to the phone that sends the SMS. Numbers and message text are never logged.
- **At-least-once:** a phone that sends and then disappears before confirming may cause a second SMS. That is better
  than a lost SOS.
- Tested by `RelayTest`.

## 18. Shared internet

**What it is.** One phone's internet connection, used by the whole group.

**What it does.** Phones without a connection go online through a phone that has one. Tap **Weather ×4** or
**Check ×5** on any phone, coordinator or worker. The results show which phone fetched each answer.

**How it is implemented.**
- `job/Gateway.kt` defines typed requests (weather, internet check). Each request is one task of kind `fetch`.
- Only phones with working internet advertise `fetch`.
- A request started on a worker is sent to the coordinator, which hands it to an online phone. Results stream back to
  the phone that asked.
- **Safety:** only allow-listed HTTPS hosts, no redirects, and a size cap. Weather data comes from Open-Meteo.

## 19. Offline group chat and files

**What it is.** A group chat that needs no internet.

**What it does.** Send messages, photos, videos and PDFs to every phone in the group. A transcript or a shrunk video
can be sent straight into the chat. A banner shows new messages on any screen.

**How it is implemented.** `engine/GroupChat.kt` sends each message to the group, encrypted per link like every other
packet. Files are split into frames and put back together. `engine/ChatNotifier.kt` shows the new-message banner. With
extended range on, chat also reaches phones through other phones.

## 20. Push-to-talk voice messages

**What it is.** Voice notes for the group.

**What it does.** Hold the mic button in the chat, speak, let go: the voice note goes to every phone.

**How it is implemented** (`screens/chat_screen.dart` plus the native recorder).
- Recording starts the moment the button is pressed, so the first words are not lost.
- If the finger lifts while the recorder is still starting, recording stops as soon as it has started, so it never
  keeps running.
- The audio is recorded small, in a speech-quality format, so it crosses the radio quickly.
- The mic and send buttons share one fixed spot, so the layout doesn't jump.

## 21. Synced speakers

**What it is.** Every phone plays the same track at the same moment.

**What it does.** Pick the built-in metronome or any audio file and play it on all phones in step. Each phone shows how
far it is from the plan.

**How it is implemented.**
- **Group clock** (`sync/Speakers.kt`): phones exchange timestamps over the mesh to estimate the coordinator's clock
  and how accurate that estimate is.
- **Play plan:** the coordinator announces "start the track at this group time".
- **Staying in step** (`engine/SpeakerPlayer.kt`): every second each phone compares its player position with the plan
  and nudges its playback speed slightly to catch up or slow down, instead of jumping.
- Tested by `SpeakerTest`, where phones whose clocks are far apart still agree on the group clock.

## 22. Sensing mesh

**What it is.** Every phone is also a sensor.

**What it does.**
- **Room snapshot:** noise, light, motion and battery from every phone, with one tap.
- **Remote camera:** take a photo on another phone.
- **Synchronised capture:** fire on several phones at the same moment.

Only levels are kept, never audio.

**How it is implemented.** `job/Sensing.kt` sends a survey task to every phone, each answering for itself.
`engine/Sensors.kt` reads the microphone level, light sensor and motion sensors, and CameraX takes the photos.

---

# Seeing and controlling the mesh

## 23. Mesh bar on every screen

**What it is.** A strip pinned under each feature's title.

**What it does.** It shows the phones in the group and, for that feature's latest job, how many tasks each phone did
and how long the job took. Tap it to open the task chart.

**How it is implemented.** `widgets/mesh_bar.dart` reads the live state and the job task log, and draws a stacked bar
in each phone's colour.

## 24. Live task chart and "Why this phone?"

**What it is.** A timeline of every task, and the scheduler explaining its choices.

**What it does.** Each task is a bar showing when it was sent, worked on and returned, on the row of the phone that ran
it. Tap a bar to see why that phone got it: each phone's estimated finish time at the moment of the choice.

**How it is implemented.** The coordinator records its estimates with every assignment (`Why.kt`), and the app draws
them (`widgets/task_chart.dart`). Tested by `WhyTest`.

## 25. "This phone only" baseline

**What it is.** A switch on every job to run it on this phone alone.

**What it does.** It runs the same code without the radio, so you can compare honestly whether the mesh is faster. The
screen keeps both times. Sometimes a single phone wins (light work, big files), and the app shows that too.

**How it is implemented.** The same task list runs through the same executors one after another on this phone, and both
times are logged as `BENCH` lines.

## 26. Trust controls

**What it is.** Each owner stays in charge of their own phone.

**What it does.**
- Set a battery floor, run only while charging, or cap CPU use. The phone also backs off when it gets hot.
- A bar shows whenever the mesh is using the mic or camera.
- There is a log of everything that ran on this phone, and the coordinator can remove or ban a phone.

**How it is implemented.** `Trust.kt` checks these rules **on the phone itself**. When a rule applies, the phone tells
the coordinator only "paused" and the reason, and gets no more work. Tested by `TrustTest`.

## 27. Mesh and Activity tabs

**What it is.** The live picture and the history of the mesh.

**What it does.** The **Mesh tab** shows every phone, its role, status, abilities and tasks done, plus the QR code to
invite phones. The **Activity tab** lists every event (joins, jobs, failures, takeovers) and can be exported.

## 28. Extended range (multi-hop)

**What it is.** Reaching the group through the phones in between.

**What it does.** A phone out of the coordinator's radio range can still chat, send files and send SOS messages through
other phones.

**How it is implemented.**
- `hop/HopRouter.kt` and `hop/HopLinks.kt` flood group packets (chat, files, Relay SOS, presence, the speaker clock)
  from phone to phone, with a unique id, a hop limit and the path so far.
- Each hop link has its own key derived from the pairing code.
- Work tasks stay on the coordinator's links.

**Status:** implemented and tested in simulation (`env=fake`, `HopTest`).

## 29. Simulator mode

**What it is.** The full app on a single device.

**What it does.** **Try the simulator** runs the same engine with virtual phones, so the app can be explored without
several phones. Every simulator screen carries a **SIMULATED** banner, and simulated phones never send real SMS.

**How it is implemented.** The engine starts virtual phones over `FakeNetwork`, running the same executors slowed down by
a factor (`MeshEngine.kt`).

## 30. Onboarding, foreground service and themes

- **Onboarding:** three steps: permissions (asked only when a feature needs them), Bluetooth and Wi-Fi, and a phone
  name.
- **Foreground service** (`engine/MeshService.kt`): keeps the mesh alive with the screen off.
- **Themes:** dark and light, in graphite and orange, with the Manrope and Roboto Mono fonts.
- **Diagnostics screen:** radio state, logs and the measured `BENCH` lines.
