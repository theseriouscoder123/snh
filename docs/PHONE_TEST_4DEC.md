# Real-phone test session — 4 Dec 2026

Everything built since 1 Dec has only run on the laptop (JVM tests, `env=fake`) or the emulator (`env=sim` /
`env=emulator`). This session runs every owed test on real phones in one sitting, ordered so that the risky ones come
early enough to fix tomorrow, and the disruptive ones (airplane mode) come late.

**Time:** about 4 hours with breaks. **Rule:** don't fix code mid-session unless a section is blocked; note it and move
on. Claude reads the logs after each section and fills in the results.

How to report back after each section: paste the summary that `collect_logs.ps1` prints, plus what you saw on screen
(pass / fail and anything odd). Screenshots help for UI problems.

---

## 0. Before you start (laptop, ~30 min, can be done tonight)

### 0.1 Build and install
The speech models (`assets/vosk-*`) and plugins (`assets/plugins`) are already on the laptop. If the plugins were
changed since, rebuild them first (`.\gradlew :mesh-core:buildPlugins`).

```powershell
cd app; flutter build apk --release --split-per-abi; cd ..
```
```powershell
powershell -File tools/install_all.ps1
```
`install_all.ps1` picks the right APK for each phone's CPU. The app keeps its data (installed plugins, trust settings,
downloaded translation models) across updates.

### 0.2 Phones and their adb serials
```powershell
powershell -File tools/devices.ps1
```
| Label | Phone | Android | adb serial | Connection |
|---|---|---|---|---|
| P | Pixel 8 | 17 | `adb-46211VDJH00184-2kU5AA._adb-tls-connect._tcp` | **wireless adb (condition to record)** |
| M | Galaxy M04 | 14 | `R9ZW800F19Z` | USB |
| A | Galaxy A31 | 12 | `RF8N61FF4AX` | USB |
| N | 4th phone (fill in) | | | USB |

Set them once in the PowerShell window you'll use all session (fill in N):
```powershell
$P="adb-46211VDJH00184-2kU5AA._adb-tls-connect._tcp"; $M="R9ZW800F19Z"; $A="RF8N61FF4AX"; $N="<serial>"
```

### 0.3 Room setup
- All phones charged to **60 %+** (battery affects the line of succession and the trust tests). Note each level.
- Phones on the table, ~1 m apart; laptop nearby. Wi-Fi and Bluetooth **on** on every phone.
- Give each phone a short name in the app's "Device name" field: `Pixel`, `M04`, `A31` and a name for N.
- Use a **new random pairing code** each session (the app suggests one). Don't use 111111 on camera.
- Sample photos on the Pixel (for section 5 and 10), if they aren't there from 1 Dec:
  ```powershell
  adb -s $P push sample_photos /sdcard/Pictures/DeviceMesh
  ```
- Laptop: open `tools/stopwatch.html` full screen (for section 7).

### 0.4 Clear old logs on every phone
```powershell
foreach ($s in $P,$M,$A,$N) { adb -s $s logcat -c }
```

### 0.5 After every section: save that section's logs
Replace `s1` with the section number each time:
```powershell
$sec="s1"; powershell -File tools/collect_logs.ps1 -Clear; New-Item -ItemType Directory -Force logs/4dec/$sec | Out-Null; Move-Item logs/*.log logs/4dec/$sec/
```
(`logs/` is gitignored. The summary it prints is what to paste back.)

---

## 1. Join by QR code (#7) — 10 min
1. **Pixel:** "Approve each phone that joins" on, "Low-disruption radio (test)" **off** → **Start a mesh (coordinator)**.
   The pairing card shows a QR code.
2. **M04, A31, N:** **Join by QR code** → point at the Pixel's QR. Allow the camera if asked.
3. **Pixel:** approve each phone after checking the 4-digit code matches on both screens.

Look for: each phone joins without typing; a snackbar "Joining Pixel's mesh". A phone pointed at any other QR code
says it isn't a DeviceMesh join code. → save logs `s1`.

Keep this mesh for sections 2–6.

## 2. Radio baseline: run 4b (RTT + throughput) — 10 min
**Pixel:** Diagnostics (speedometer icon) → **RTT ×100**, wait until "busy" clears → **Throughput**.
Look for: no phone declared dead. → save logs `s2`.

## 3. Fractal + live task chart + "Why this phone?" (#8) — 15 min
**Pixel:** Mesh fractal → Grid 8×8, Detail **Benchmark** → **Render across the mesh**, 3 times.
1. The live task chart fills while rendering: one lane per phone, solid = computing, light = waiting/radio.
2. Tap a tile, then a bar in the chart: the sheet says why that phone got it and lists every phone's estimate.
3. Screenshot one chart and one "Why" sheet (for the video).

Look for: bars drawn cleanly (solid parts on top), lanes for all 4 phones, sensible reasons. → save logs `s3`.

## 4. Plugins (Demo D, #5) — 25 min
4a. **WebAssembly speed on each phone** (any role works): on each of Pixel, M04, A31, N → Diagnostics → **WASM plugin
speed**, wait ~20 s. → save logs `s4a`.

4b. **Marketplace:**
1. **Pixel:** Plugins → note the publisher fingerprint → **Julia set → Sign & share**.
2. **M04, A31:** the offer card appears → compare the fingerprint with the Pixel's screen → **Trust & install**.
3. **N:** **Decline**.
4. **Pixel:** Plugins → "Who can run them" shows ✓ for Pixel/M04/A31, not N → **Run across the mesh** (Heavy).
   Look for: a Julia set (not the Mandelbrot), N draws no tiles.
5. **Pixel:** Security demos → **Tampered plugin → Share**. Every phone's timeline: rejected, "changed after signing".
6. **Pixel:** **Sneaky renderer → Share**. Every phone: rejected, "asks for host access (env.http_get)".
7. **Pixel:** **Never-ending renderer → Share**; accept on M04 and A31. Then Plugins → Never-ending renderer → **Run
   across the mesh** (Quick). Expected: the job stops after ~20 s with "failed on 2 phones: plugin ran longer than
   10000 ms", and **no app closes** on any phone. Then run Julia once more: it works.
8. Clean up: **Remove** the never-ending renderer on every phone that has it.
→ save logs `s4b`.

## 5. Offline photo analysis (regression check) — 10 min
**Pixel:** Offline photo analysis → Pick photos → the 14 sample photos → **Analyse**, 3 times.
The Pixel-alone baseline from 1 Dec stands, so no single-phone run is needed. → save logs `s5`.

## 6. Live interpreter (Demo A, #2) — 30 min
1. Each phone needs the translation models once: Live interpreter → **Download offline translation on this phone**
   (internet needed, ~60 MB). Wait for "ready" on all phones.
2. **Pixel:** Live interpreter → **Hindi → English** → **Spread across phones** → **Self-test**. Then the same for
   **English → Hindi**. Look for: the sentence passes through 4 different phones; the last phone speaks.
3. **Live:** **Start interpreting**, speak a short Hindi sentence near the listening phone, pause; repeat 3 sentences.
   Then English → Hindi, 3 sentences.
4. Note: was the Hindi voice understandable on the budget phones? How long from the end of speech to the spoken
   translation (the app logs it)? Any phone too slow or out of memory?
→ save logs `s6`.

## 7. Sensing mesh (#6) + mic/camera bar (#9) — 20 min
1. **Pixel:** Sensing mesh → **Take a room snapshot**. While it runs, look at the workers: each shows the red bar
   "The mesh is using this phone's microphone right now". Cover one phone's camera/light sensor and move another,
   then repeat: the summary names the darkest / moving phone.
2. **Remote camera:** pick M04 → **Take photo**. M04 shows the camera bar; the photo appears on the Pixel.
3. **Synced capture:** stand all phones so their cameras see the laptop's `tools/stopwatch.html` → **Capture on all 4
   at the same moment**. Write down the clock value visible in each photo (zoom in on the Pixel). The spread between
   them is the real sync error (resolution ~16 ms because of the screen).
→ save logs `s7`, and send the 4 stopwatch readings.

## 8. Trust controls (#9) — 20 min
1. **CPU cap:** M04 → Trust controls → CPU **25 %**. Pixel: fractal Benchmark once. Look for: M04 draws far fewer
   tiles than before; its "Why" note shows a slower learned time. Set M04 back to **no limit**.
2. **Pause:** A31 → Trust controls → **Pause sharing**. Pixel timeline: "A31 paused: paused by its owner"; the fractal
   gives A31 no tiles; the "Why" sheet lists A31 as paused. Unpause.
3. **Battery floor:** on N, set the battery floor **above** its current level (unplugged). It pauses with "battery …%
   is below its …% floor". Set it back to 15 %.
4. **What ran on this phone:** on M04, open Trust controls and check the list matches what it did.
5. **Remove:** Pixel → N's card → remove icon → **Remove**. N shows it was declined; tap "Join a mesh" on N again: it
   is turned away. (N rejoins in section 9 via a new mesh.)
→ save logs `s8`.

## 9. Kill the coordinator (Demo B, #3) — 30 min
**Why the M04 coordinates here:** airplane mode cuts wireless adb, so killing the Pixel would lose its logs. With the
M04 (USB) as coordinator, the first phone in line takes over and all logs survive. First in line = most CPU cores among
phones with ≥30 % battery or charging (then RAM): normally the Pixel (9 cores). If N has more cores, N takes over
instead; that's correct behaviour, just note which phone it was.

1. Everyone: leave the mesh. **M04:** Start a mesh (coordinator), approval on. Pixel, A31, N join (QR) and are approved.
2. Wait 10 s (the roster reaches everyone).
3. **A31:** "Mesh fractal (start it from this phone)" → Grid 8×8, **Benchmark** → **Render**.
4. When about a third of the tiles are in: **M04 → airplane mode** (quick settings).
5. Look for, in order:
   - ~8 s later the **Pixel** (or whichever phone is first in line) shows the coordinator screen with "Coordinator M04 was lost: this phone took over".
   - A31's timeline: "Rejoined the mesh after the coordinator was lost (x s)"; N rejoins too, no approval taps.
   - The fractal **finishes on the A31** with a correct image.
6. M04 airplane mode off, then **Leave mesh** on the M04 right away: it still thinks it is the coordinator, and left
   running it would make a second mesh (the known split-brain case, D-014).
7. Repeat steps 1–6 **two more times** (3 runs total).
8. Optional, for the video: one run with the **Pixel** as coordinator and airplane mode on the Pixel (its logs are lost
   until wireless adb reconnects: `adb connect` from Android's Wireless debugging screen).
→ save logs `s9`.

## 10. NON_DISRUPTIVE A/B test — 30 min
1. Everyone: leave the mesh. On **every** phone switch on **Low-disruption radio (test)**. Pixel coordinates; others
   join (QR) and are approved.
2. Repeat **section 2** (RTT ×100 + Throughput).
3. Repeat **section 5** (photo analysis ×3).
4. **Run 3b scenario:** start a photo analysis, put **A31** in airplane mode ~3 s in; after the job, A31 airplane mode
   off and **wait 60 s** watching the M04 and N. On 1 Dec (balanced), the A31's return made Nearby re-host the Wi-Fi
   Direct group and the M04 dropped too. Does M04 stay connected now?
5. Repeat the same 3b scenario once with the switch **off** on every phone (to see the drop again under today's
   conditions).
→ save logs `s10`. Every BENCH line carries `radio=balanced` or `radio=non_disruptive`, so the summary separates them.

## 11. Run 4c: 10-minute soak — 15 min (can run during a break)
Mesh with the radio setting that did better in section 10. **Pixel:** Diagnostics → **Soak 10 min**. Don't touch
the phones. → save logs `s11`.

---

## 12. Relay: one bar of signal (#10) — 20 min
Needs: at least two phones with a SIM that can send SMS, and a number you're happy to receive the texts (your own
second phone is ideal). Normal SMS charges apply.
1. On every phone open **Relay** (Home tile). Allow location when asked. Type the receiving number on each phone.
2. On two phones with SIMs (say the A31 and the M04), switch on **Send texts for the group** and allow SMS. The top
   card should read "Texts go out via A31, M04" on every phone, the Pixel included.
3. On the Pixel (or any phone), tap **Check in**. Expect: a text arrives on the receiving phone with a map link, and the
   message shows "Sent via …" on every phone.
4. Handover: on the phone that sent it, turn its SIM off (Settings → SIM → off) or turn on airplane mode and then turn
   Bluetooth and Wi-Fi back on. Its status should change to "No signal" within a few seconds. Tap **SOS** on another
   phone. Expect it to go out via the other SIM phone.
5. No signal anywhere: take signal away from both SIM phones, post a check-in, and watch it show "Waiting for signal".
   Give one phone its signal back. Expect the text to go out within a few seconds, with no tap.
6. Logs to keep: `BENCH metric=relay_delivery_ms` (coordinator), `BENCH metric=relay_sms_send_ms` (senders),
   `MESH relay_signal`, `MESH relay_failed`.
Record: which phone sent each message, the time from posting to sent, whether any duplicate text arrived.

## Results to fill in (Claude fills numbers from the logs; you fill what you saw)
| # | Test | Saw on screen (pass / fail / notes) | Key numbers |
|---|---|---|---|
| 1 | QR join | | discovery_ms, connect_ms |
| 2 | RTT / throughput (balanced) | | rtt_ms p50/p95, throughput_kBps |
| 3 | Fractal Benchmark ×3, chart, Why sheet | | mandelbrot_job_ms |
| 4a | WASM speed per phone | | wasm_tile_ms (kotlin/webview/chicory), runaway stop |
| 4b | Plugin marketplace + 3 security demos | | plugin.julia_job_ms |
| 5 | Photo analysis ×3 | | label_job_ms |
| 6 | Interpreter self-test + live | | interpreter_latency_ms |
| 7 | Snapshot, remote photo, synced capture | | snapshot_ms, capture_late_ms, stopwatch spread |
| 8 | Trust controls | | |
| 9 | Failover ×3 | | failover_rejoin_ms, time to "took over" |
| 10 | NON_DISRUPTIVE A/B | | rtt/throughput/photo per radio; did M04 drop? |
| 11 | 10-min soak | | soak_lost per phone |

**Record with every measurement:** Pixel on wireless adb; phone battery levels at the start; distance between phones;
Wi-Fi network (or none); the radio setting.
