# CLAUDE.md — SNH'26 App Development Track: DeviceMesh (SNH-AD-04)

You are helping a solo participant build an entry for **SNH'26 (SpectoV National Hackathon), App Development track**.
Build window: **1–8 Dec 2026**. Submission deadline: **8 Dec 2026, 11:59 pm IST** (extended from 6 Dec, announced 6 Dec; aim to submit the evening of 8 Dec
with a few hours' buffer). Feature plan v2 (9 items, 4 video demos) is in `docs/PLAN.md`.
Judging is likely remote, so the demo video, README and measured numbers carry most of the score.

## Current phase: BUILD — DeviceMesh (SNH-AD-04)
Nearby Android phones temporarily form one cooperative compute mesh: discovery, capability exchange, task partitioning,
distributed execution, failure detection + workload migration, result aggregation, security controls.
Chosen on 1 Dec after the spike (see `docs/DECISIONS.md` D-001). The spike's measured baseline is in `docs/spikes/RESULTS.md`.

## Read these first
1. `docs/00-hackathon-brief.md`: rules, rubric, submission requirements, open questions
2. `docs/01-problem-statements.md`: what AD-04 requires (the expected-output checklist)
3. `docs/DECISIONS.md`: what was decided and why
4. `docs/spikes/RESULTS.md`: measured baseline + known problems (what fought back)
5. `docs/05-submission-checklist.md`: what the final submission must contain

## Architecture
- **Flutter** = all UI (`app/lib`). Android only.
- **Kotlin engine** = all mesh logic, running natively in the Flutter app's Android side:
  - `mesh-core/` (root Gradle build): pure Kotlin/JVM, **NO Android imports**. Transport interface, FakeNetwork,
    protocol, security (per-link AES-GCM keys from the pairing code, replay window, join approval), fragmentation, Coordinator (registry, scheduler, failure detector, migration, aggregator), Worker.
  - `app/android/app/src/main/kotlin/dev/snh26/devicemesh/`: `engine/NearbyTransport` (Nearby Connections),
    `engine/MeshEngine` (session singleton), `engine/MeshService` (foreground service), `MainActivity` (platform channels).
  - The app consumes mesh-core through a **Gradle composite build** (`includeBuild("../..")` in `app/android/settings.gradle.kts`).
- Bridge: MethodChannel `dev.snh26.devicemesh/engine` (commands) + EventChannel `dev.snh26.devicemesh/state` (state JSON, 2 Hz).

## Hardware
3 physical Android phones (details in `docs/spikes/devicemesh-spike-plan.md` §Devices):
Pixel 8 (Android 17, wireless adb only), Galaxy M04 SM-M045F (Android 14, USB), Galaxy A31 SM-A315F (Android 12, USB).
- The Pixel stays on **wireless adb permanently** (participant's decision, 1 Dec evening). Spike soak #1 linked wireless
  adb to Nearby flapping, but Phase 6 runs with it on were stable. Record "Pixel on wireless adb" as a condition with
  every real measurement, and suspect it first if the Pixel's link flaps.
- Emulators are fine for UI work. They are **not** valid for Nearby Connections or performance numbers.

## Repo layout
```
CLAUDE.md
docs/                 context, decisions, results, submission checklist
docs/spikes/          spike plan (archived) + RESULTS.md (measured baseline)
mesh-core/            pure Kotlin/JVM mesh engine + tests (NO Android imports)
app/                  Flutter app (Android only); native engine glue in app/android/app/src/main/kotlin
tools/                adb helper scripts, log/benchmark parsers
gradle/libs.versions.toml   single version catalog for mesh-core AND app/android
```
Packages: `dev.snh26.mesh` (mesh-core), `dev.snh26.devicemesh` (app). Application id `dev.snh26.devicemesh`.

## Build, test, run
- Engine tests: `./gradlew :mesh-core:test` (JDK 21: Android Studio's JBR; set `JAVA_HOME` to it).
  Use `kotlinx-coroutines-test` virtual time for anything timing-based.
- Dart: `cd app && flutter analyze && flutter test`.
- Speech models (once, not committed): `python tools/fetch_models.py`.
- Plugins (after editing `plugins/*/plugin.wat`; output not committed): `./gradlew :mesh-core:buildPlugins`.
- APK: `cd app && flutter build apk --release --split-per-abi` (~150 MB per CPU type), then
  `powershell -File tools/install_all.ps1` (picks each phone's APK).
- Measurements: `powershell -File tools/collect_logs.ps1` (pulls BENCH/MESH/SETUP logcat from every phone and summarises).

## Stack and conventions
- Kotlin + Gradle Kotlin DSL + version catalog; Flutter stable + Dart. Use current **stable** versions and check them
  against official docs/Maven rather than memory. Note pins that are deliberately not latest (with the reason) in the catalog.
- **Pure logic goes in `mesh-core`** so it is tested on the JVM with no device. New scheduler/failure behaviour gets a
  FakeNetwork test first. Flutter models get Dart unit tests.
- Small commits with clear messages (`feat(core): speed-aware scheduling`).

## Working with the human (important)
- You cannot see the phones. When a step needs a physical device, **stop and give exact instructions**: the adb commands
  (with `-s <serial>`), what to tap, and what to look for. Then wait for the output. Never guess what a device did.
- Emit machine-parseable log lines for anything measured, e.g. `BENCH spike=mesh env=real metric=rtt_ms value=42 peer=B`,
  and summarise them with `tools/bench_summary.py`.

## Hard rules (hackathon compliance)
- **Never fabricate or estimate results.** Only record numbers that were actually measured. Label simulated numbers
  (FakeNetwork) as `env=fake`. Fabricated results or demos get you disqualified under the rules.
- **Originality:** all project code is written during the hackathon (from 1 Dec). Libraries, SDKs and open models are fine.
- **Disclosure:** every significant third-party library, API, model or dataset goes in `docs/AI_DISCLOSURE.md`
  (name, version, purpose, license) the moment you add it. AI-assisted development is allowed but must be disclosed.
- **Explainability:** the participant must be able to explain every part during evaluation. Keep code simple, add a
  short "why" comment on non-obvious logic, and record design choices in `docs/DECISIONS.md`.
- No secrets in the repo. No confidential or personal data in the repo, logs or demo.
