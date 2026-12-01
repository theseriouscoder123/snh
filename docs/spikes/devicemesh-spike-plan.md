# Spike A plan: DeviceMesh (SNH-AD-04) — ARCHIVED

> Written for the 1 Dec spike. Since then `mesh-app` (the Kotlin debug app) was folded into the Flutter app in `app/`;
> its NearbyTransport now lives in `app/android/app/src/main/kotlin/dev/snh26/devicemesh/engine/`.

**Timebox:** 3.5 h. Modules: `mesh-core` (pure JVM), `mesh-app` (Android).

## Devices (fill in before starting)
| Label | Model | Android version | adb serial | Camera | Notes |
|---|---|---|---|---|---|
| A | Google Pixel 8 (`shiba`) | 17 (SDK 37) | `adb-46211VDJH00184-2kU5AA._adb-tls-connect._tcp` (wireless adb) | yes | Play services 26.45.31. Also the LifeCache device |
| B | Samsung Galaxy M04 (SM-M045F) | 14 (SDK 34) | `R9ZW800F19Z` | yes | Play services 26.45.31 |
| C | Samsung Galaxy A31 (SM-A315F) | 12 (SDK 31) | `RF8N61FF4AX` | yes | Play services 25.18.33 (outdated) |
| D | — | | | | not available |

## Risks this spike must retire (in priority order)
| # | Risk | Why it matters |
|---|---|---|
| M1 | Can scheduling, failure detection and workload migration be built and tested quickly **without phones**? | It's the part judges score, and the part Claude Code can iterate on alone |
| M2 | Can 3–4 real phones discover, connect and exchange realistic payloads **stably**, with usable latency and bandwidth? | Real-world radio behaviour is the biggest unknown |
| M3 | Does the same core logic run unchanged over the real transport? | Proves the fake-mesh approach isn't wasted work |

---

## Key design decision: a transport abstraction plus a fake network

All mesh logic depends only on this interface (in `mesh-core`):
```kotlin
@JvmInline value class NodeId(val v: String)

sealed interface TransportEvent {
    data class PeerFound(val peer: NodeId) : TransportEvent
    data class PeerLost(val peer: NodeId) : TransportEvent
    data class Connected(val peer: NodeId) : TransportEvent
    data class Disconnected(val peer: NodeId) : TransportEvent
    data class Message(val from: NodeId, val bytes: ByteArray) : TransportEvent
}

interface Transport {
    val localId: NodeId
    val events: Flow<TransportEvent>
    suspend fun startAdvertising()
    suspend fun startDiscovery()
    suspend fun connect(peer: NodeId)
    suspend fun send(peer: NodeId, bytes: ByteArray)
    suspend fun disconnect(peer: NodeId)
}
```
- `FakeNetwork` (in `mesh-core`, for tests): creates N `FakeTransport`s with **seeded, deterministic** behaviour:
  configurable latency (mean + jitter), drop probability, bandwidth (bytes/s), `kill(node)`, `revive(node)`, `partition(setA, setB)`.
  Run it under `kotlinx-coroutines-test` virtual time so failure tests take milliseconds.
- `NearbyTransport` (in `mesh-app`): the same interface over Google **Nearby Connections**.

---

## Block 1 — M1: mesh core on the fake network (≈90 min, test-driven, no phones)

### Protocol (kotlinx.serialization)
`Hello{node, capabilities}` · `Capabilities{cpuCores, ramMb, hasCamera, hasMic, batteryPct, charging, netType}` ·
`Heartbeat{seq}` · `TaskAssign{jobId, taskId, payload}` · `TaskResult{jobId, taskId, result}` · `TaskAck`.

### Components
- [ ] **Coordinator:** the simplest rule (e.g. lowest NodeId, or the device that started the job). Stretch: re-election if it dies.
- [ ] **Capability registry:** who can do what, updated by heartbeats.
- [ ] **Scheduler:** split a job into tasks and assign by capability and current load (weighted round-robin is enough).
- [ ] **Failure detector:** heartbeat every 1 s. A node is suspect after 3 missed, dead after 5 (configurable).
- [ ] **Migration:** a dead node's unfinished tasks get reassigned. Duplicate results are ignored (idempotent by taskId).
- [ ] **Aggregator:** collects results and completes the job.
- [ ] **Security (minimum for the spike):** a session key from a pairing code and an HMAC on every message. Note the plan for real encryption.

### Spike workload
A clearly parallel job, e.g. split an image into N tiles → each task runs a CPU-heavy filter or hashing → stitch the results.
(Later in the real demo: camera frames from the phone with the camera, inference spread across the others.)

### Tests that must pass
- [ ] 4 nodes, no faults → job completes and the result equals the single-node result.
- [ ] Kill 1 worker mid-job → job still completes correctly. Measure time to detect and time to recover.
- [ ] 10% message drop → job completes (retries/acks work).
- [ ] Speed-up vs a single node under simulated bandwidth (report the number).

---

## Block 2 — M2: real phones over Nearby Connections (≈75 min)

- Library: `com.google.android.gms:play-services-nearby`. Check the current version and docs:
  https://developers.google.com/nearby/connections/overview
- Strategy: start with **P2P_STAR** (coordinator as the hub, typically higher bandwidth). Note **P2P_CLUSTER** as the alternative for a true M-to-N mesh.
- Permissions vary by Android version (Bluetooth scan/advertise/connect, Wi-Fi state, nearby Wi-Fi devices on 13+, fine location on
  older versions). **Check the current required list in the docs** and request at runtime.
- **The API no longer turns Bluetooth/Wi-Fi on for you (change from late 2026).** The app must check radio state and ask the user to enable them.
- Same APK on all phones, with a role picker (Coordinator / Worker) on a debug screen.

### Measurements (log as `BENCH spike=mesh ...`, collect from all devices with `tools/collect_logs.sh`)
- [ ] Discovery time and connection time per peer
- [ ] RTT: 100 small ping-pongs per peer (p50, p95)
- [ ] Throughput: 100 KB JPEG-sized payloads and a 1 MB payload
- [ ] Stability: 3+ phones connected for 10 min (any drops?)
- [ ] Disconnect detection: turn on airplane mode on one worker and measure time until the coordinator notices

The human performs the physical steps. Claude Code supplies the exact adb commands, e.g.
`adb -s <serial> install -r mesh-app/build/outputs/apk/debug/mesh-app-debug.apk` and `adb -s <serial> logcat -s MESH BENCH`.

---

## Block 3 — M3: plug the real transport into the core (≈45 min)
- [ ] Run the same tile job from Block 1 across real phones through `NearbyTransport`.
- [ ] Kill one worker (airplane mode or force-stop) mid-job → the job completes via migration.
- [ ] Record wall-clock time vs running the job on one phone.

---

## Pass criteria
- **Gate:** ≥3 real phones stable for 10 min **and** the fake-network failover test passes.
- Nice to have: the real job survives a node kill.

## Record in `docs/spikes/RESULTS.md`
Test results, every measured number, what broke on real hardware, time per block, and what Claude Code handled
autonomously vs what needed the human with phones in hand.
