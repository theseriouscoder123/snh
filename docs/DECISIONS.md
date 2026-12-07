# Decisions log

Newest first. One entry per meaningful decision: what was decided, why, and what we gave up.

---

## D-030 — Interpreter off the Home screen; three heavy media jobs, voice messages, SMS readiness, one mesh bar
**Date:** 6 Dec 2026
**Decision:**
- **Live interpreter hidden.** On the 5–6 Dec phone test it did not do its job reliably, so its tile is gone from Home.
  The code and its tests stay, but it is no longer part of the demo. It is replaced by three jobs where splitting work
  across phones pays off, because each item is seconds of CPU or hardware-encoder time:
  - **Transcribe** (long recordings to searchable text, offline). This phone decodes the audio to 16 kHz mono and cuts it
    about every 30 s, at the quietest 100 ms within ±4 s, so no word is cut in half. Each phone with the Vosk model for
    that language transcribes some pieces; the text is joined in order with timestamps. Capability: `transcribe.en`,
    `transcribe.hi`, advertised only when the model is loaded.
  - **Video shrink.** This phone cuts the compressed video at its keyframes (whole groups of pictures, so every segment
    decodes on its own, with no re-encode needed to split). Each phone decodes its segments straight into its hardware
    H.264 encoder's input surface. This phone joins the segments with `MediaMuxer` and copies the sound unchanged. The
    target bitrate is never above 60 % of the source's, so an already small video can't come out bigger. Capability
    `vshrink`, only on phones whose encoder handles 1080p.
  - **Photo shrink.** A batch of photos is resized and recompressed, one photo per task. Re-encoding drops all metadata,
    including GPS location. Faces can be blurred too.
  - Each job has a **This phone only** switch and a compare button, so the screen shows the honest baseline. Radio
    throughput (about 0.4–1.4 MB/s measured earlier) means data-heavy jobs may not beat one phone; that is shown, not hidden.
- **Push-to-talk voice messages** in the group chat: hold the mic, let go to send (AAC 16 kHz mono, about 4 KB/s), so a
  voice note is small enough for a multi-hop route.
- **Relay: SMS readiness per phone.** On the phone test a relay text did not go out, most likely because the chosen phone
  did not have SMS permission. Each phone now advertises `sms.state.<ready|off|no_permission|no_signal|no_sms>`, and
  the coordinator lists every phone's state with what to fix. There is a **Send a test text** button (it asks first).
  Number format: country code and number, for example +91 98765 43210, or a plain 10-digit number. If Android greys
  out the SMS permission for a sideloaded app: App info → ⋮ → Allow restricted settings.
- **One mesh bar.** Every feature screen has the same strip pinned under its title: the phones in the group, and for that
  feature's latest job, the live split by phone and the time taken. Tap it for the full task chart. Each screen also has
  its own result actions (save, share, send to the group), so it works as a small app.
**Why:** The participant asked for high-value jobs that show real mesh computing, and for every feature to stand alone
with the mesh's part clearly visible.
**Trade-off:** These are new code on the last day. They were tested in mesh-core (`MediaJobsTest`, env=fake) and on the
emulator simulator (env=sim) before the phone test. No real-phone speed-up is claimed until it is measured.

## D-029 — From demo screens to small apps (feedback from the 5–6 Dec phone test)
**Date:** 6 Dec 2026
**Decision:** After the phone test the participant asked for the feature screens to work like small apps, not demos:
- **Synced speakers:** the coordinator gets a music player: play / pause, a seek bar, restart, stop and repeat
  (on for the metronome, off for a song). Pause sends STOP with the position, so play resumes there; a seek is a new
  plan from that position. Turning repeat on or off mid-track sends a new plan *on the same timeline*, which each
  phone adopts without restarting its player (nothing is heard). Every other phone shows a **now playing** bar under
  every page, with **Mute this phone** (silent but still in step, so unmuting is instant).
- **Document scanner:** pages are collected first (camera shots one by one, or several from the gallery, each
  removable), then scanned together. Several pages were already one text-reading task per page, so the OCR side
  needed no change. Options (mesh / this phone, searchable PDF) sit in one small card; the task chart stays.
- **Group chat:** attach from the camera or several photos / videos at once (sent one after another so they don't
  compete). Unread messages show as a badge on the chat tile, a banner on any other page, and an Android notification
  when the app is in the background (lock screen shows only "new message"; the text is never logged).
- **Mesh closed:** when the coordinator closes the mesh, each worker stops, closes whatever page was open and the start
  screen says why. Only an explicit close does this; losing the coordinator still means failover, so rejoin and
  failover speed are unchanged.
- **Home tiles:** the Document scanner tile appears only once a phone in the mesh has the plugin; until then the Plugins
  tile says it is available. The scanner, chat and speakers tiles got their own illustrations.
**Why:** Judges see the app working, not just the mechanism. These are UI and control changes on top of the tested
mechanisms; the measured behaviour (scheduling, clock sync, speed nudging) is unchanged.
**Trade-off:** More UI to keep explainable; each change is small and local to its screen.

## D-028 — Synced speakers: one group clock over the mesh, players that correct themselves
**Date:** 5 Dec 2026
**Decision:** Every phone plays the same track at the same moment. The coordinator's steady clock (Android
`elapsedRealtime`, which never jumps) is the group clock. Every other phone keeps asking it the time over the multi-hop
layer (five quick questions, then one every 3 s) and estimates the offset with **Cristian's algorithm**, keeping the
answer with the shortest round trip (its error is at most half that round trip, which the screen shows as "clock ±N ms").
The coordinator sends the track once (TRACK packet, up to 8 MB), then a **play plan**: "start track X at group time T,
1.5 s from now". Each phone converts T to its own clock, starts its `MediaPlayer` then, and twice a second compares where
the player is with where the plan says it should be. A small gap is closed by **nudging the playback speed** (up to
±8 %, pitch kept); only a gap over 1 s is fixed by a seek, at most every 5 s. (First version seeked whenever it was
40 ms off; on the emulator a MediaPlayer seek landed hundreds of ms from its target, so it never settled and stuttered
every second. Found in the 5 Dec emulator run-through.) Each phone reports its error to the coordinator, which lists it.
**Why:** No internet and no shared clock on the phones, so the mesh has to supply one. Cristian's algorithm is the
simplest method that gives a stated error bound. A built-in **metronome track** (generated WAV, no file needed) makes
any timing difference between phones easy to hear.
**Measurement note:** the number shown is the player's reported position against the plan. It does not include each
phone's speaker output delay, which Android does not report reliably.
**Tests:** `SpeakerTest` (`env=fake`): clock-sync maths; three phones with clocks up to 412 s apart, including one two
hops away, all estimate the coordinator's clock within their stated bound; the play plan (start, loop, end); the
metronome clicks every 500 ms.

## D-027 — Persistent groups: rejoin the same group without a code, and spare phones that form a standing cluster
**Date:** 5 Dec 2026
**Decision:** Every real (never simulated) group a phone starts or joins is remembered: pairing code, role, the
coordinator's name, extended range and approval. The start screen shows it with **Rejoin / Restart the group** and
**Forget**, plus **Open straight into this group**: the app then rejoins by itself when it opens, after a 3 s countdown
that can be cancelled. A coordinator that restarts with the saved code is found again by every phone that saved it;
workers already rediscover and take over by themselves (feature #3), so a drawer of old phones on chargers re-forms its
cluster. Combine with the trust controls' *charging only* to use spare phones only while they charge.
**Why storing the code is acceptable:** it lives only in the app's private storage on that phone (like the Relay number),
is never logged or sent, the screen shows only its last two digits, and it is one tap to forget. Anyone holding it could
already join from the QR code, so keeping it does not widen who can join.
**Tests:** `saved_group_test.dart` (round trip, malformed data ignored, masking, same group keeps the auto-rejoin choice)
and the start-screen layout test with a saved group.

## D-026 — Offline group chat and file sharing on the multi-hop layer
**Date:** 5 Dec 2026
**Decision:** A Group chat screen on every phone: text messages and files (photos, videos, PDFs, up to 8 MB) to everyone
in the group. Each message shows who sent it, how many hops it travelled and which phones passed it on
("Sim-Far · 2 hops · via Sim-Fast"). Received files are saved in the app's own storage and opened or shared from the chat
(share sheet, nothing sent without the user's tap). A searchable PDF from the scanner can be sent to the group in one tap.
Chat and files from the last session are deleted when a new session starts (data minimisation). Nothing about message
content is logged, only sizes and hop counts.
**Simulator:** Sim-Far, out of the coordinator's range, answers chats and files with a message marked "(simulated user)",
so the two-hop round trip is visible.

## D-025 — Multi-hop (extended range): phones out of the coordinator's range reach the group through other phones
**Date:** 5 Dec 2026
**Decision:** An *Extended range* switch (Advanced, carried in the join QR code) lets the group reach beyond one radio
range. Group packets (chat, files, Relay check-ins and SOS, presence, speaker clock) travel phone to phone:
- **Routing:** controlled flooding with a unique id per packet (duplicates dropped), a hop limit (6) and the path so far
  (never sent back to a phone already on it). Every phone sends a small "here" beacon every 5 s, which builds a table of
  who is reachable, how many hops away and through which neighbour.
- **Links:** packets ride on the existing coordinator links, plus **hop links** between phones: on Android, Nearby's
  P2P_CLUSTER strategy, with every phone advertising as a relay and linking to up to 4 others (only one of two phones
  opens a link, so pairs don't get two). The coordinator opens no hop links: every phone in its range is already linked
  to it, and two phones share one connection, so a hop link would take over that phone's coordinator link (found in the
  5 Dec emulator run-through; regression test `aCoordinatorWhoseNameSortsFirst_stillAdmitsEveryPhoneInRange`).
- **Security:** a hop link derives its own AES-GCM key from the pairing code and both phones' fresh nonces, and counts
  only after the other phone's sealed hello decrypts, which proves it knows the code. A phone with the wrong code gets no
  link and hears nothing. Packets on coordinator links are accepted only from admitted phones.
- **Relay over hops:** a phone with no link to the coordinator floods its check-in or SOS; the coordinator puts it in the
  group's outbox and a phone with signal texts it.
- **UI:** the Mesh tab shows *Group reach* (each phone, hops, via whom); a worker that is linked only through others is
  told so on Home and on the Relay screen.
**Status:** implemented and tested in simulation (`env=fake`, `HopTest`, 9 tests, and the in-app simulator): a message walks a line of phones one
hop at a time; loops deliver once; the hop limit and addressed packets stop where they should; a phone out of the
coordinator's range chats both ways in 2 hops through the phone in between; its SOS lands in the group's outbox; a phone
with the wrong code gets nothing; without extended range the far phone is cut off (control). The simulator includes
Sim-Far, reachable only through Sim-Fast.

## D-024 — Document scanner, step two: text recognition shared across phones and a searchable PDF
**Date:** 5 Dec 2026
**Decision:** After the scan, *Make a searchable PDF* (on by default) runs a second job: each page is a task of the new
native kind `ocr` (ML Kit Latin text recognition), advertised only by phones whose model is ready, so pages are read in
parallel. The PDF (Android `PdfDocument`) draws each scanned page and an **invisible text layer** on top, each line
stretched to its box, so the PDF can be searched, selected and copied like a digital document. A `.txt` is written too.
Open, share, copy the text, or send the PDF to the group chat.
**Why:** a clean scan is an image; what people need from a stack of paper is text they can search and paste. Reading text
is real compute per page, so it is exactly the kind of work the mesh should share.
**Measurement:** `BENCH ocr_ms where=mesh|this_phone pages= words= failed= phones=` and
`BENCH scan_pdf_ms ... scan_ms= ocr_ms= pdf_ms=`; the *This phone only* switch gives the baseline.
**Tests:** `OcrTest` (`env=fake`): result round trip, plain-text page order, text placement, and capability routing
(pages come back in order, a phone without the model gets none, and the mesh beats one phone).

## D-023 — After the 4 Dec phone check: close mesh, approval switch, permissions when needed, Document scanner plugin
**Date:** 4 Dec 2026 (fixes and refinements from the participant's own check on the Pixel; Document scanner is a new
plugin for feature #5, not a new feature)
**Decision:**
- **Close the mesh for everyone.** Leaving as coordinator now offers two choices: *leave, the mesh carries on* (failover,
  as before) or *close the mesh for everyone*. Closing sends a signed `closed` message to every phone; a worker that gets
  it stops, deletes what it holds, cancels running tasks and **does not take over** (it would otherwise, because losing
  the coordinator is exactly what failover is for). Tests: `MeshControlTest` (close vs. the control case of a plain loss).
- **Approval can be switched mid-session** from the Mesh tab. Turning it **off** is confirmed and **lets in the phones
  already waiting** (otherwise they would wait for an approval that can no longer come). The setting travels in the
  roster, so a phone that takes over keeps it.
- **Permissions only when needed.** Onboarding asks only for what the mesh cannot work without (Nearby devices; on
  Android 12 and older that includes location) and recommends notifications, each with its own Allow button, so a prompt
  never asks for more than the row the user tapped. Microphone and camera are asked the first time a feature needs them
  (interpreter, room snapshot, taking a photo); SMS and location stay with Relay. Settings has a *Permissions* list with
  per-item buttons, and a permission refused for good (Android stops prompting) shows *Settings* instead of *Allow*.
- **Document scanner, the flagship plugin.** The Julia set showed the mechanics but not why a plugin matters. The new
  plugin turns a photo of a page (a handwritten list, a notice, a form) into a black-and-white scan with shadows and uneven
  light removed: something the app cannot do by itself, useful offline, and visibly split across phones (the page is cut
  into strips, ~3 per phone with the plugin; each strip appears in its phone's colour). Method: adaptive threshold
  (pixel vs. the mean of its 25 × 25 neighbourhood, via an integral image), integer maths only, so the WebView, Chicory and
  the Kotlin reference agree byte for byte. Strips carry 12 rows of padding, so the assembled page equals the page done
  in one piece (tested). No imports, 712 bytes.
- **Multi-page mode and an honest baseline** (added the same evening, after asking "is this a good use of the mesh?").
  One page is little work: on real phones the radio round trips (100+ ms each) can cost more than splitting saves, so
  one page across three phones may well be *slower* than one phone. So: with several pages (up to 20) each task is a
  whole page and each phone cleans whole pages, which is real parallel work (a register, a stack of forms). One page
  is still split into strips, as the visual demo. A **This phone only** switch runs the same tasks one after another
  on this phone through the same plugin runtime, with no radio, and *Scan the same pages…* repeats a run the other way.
  Both log `BENCH docscan_ms where=mesh|this_phone pages=… megapixels=…`, and we report whichever way it comes out.
- **Activity export:** CSV (spreadsheet) or text report into Downloads/PhoneNix (MediaStore, no permission), or through the
  share sheet. Contains the timeline, jobs and tasks run on this phone, never task data.
- Small fixes: the name field no longer refills itself after being cleared, and an empty name blocks *Get started* and
  *Save*; a theme toggle on the start screen and the Home tab.
**Why:** every item came from using the app on a real phone. The close message and the approval switch are security
controls the problem statement asks for; asking for permissions in context is the Android guideline and better UX.
**Gave up:** a perspective correction / page-edge detection step in the scanner (more code to explain; the photo is used
as taken).

---

## D-022 — App name "PhoneNix", a phoenix-mesh icon, restrained motion
**Date:** 4 Dec 2026 (polish, no new features)
**Decision:**
- The app is called **PhoneNix** (phone + phoenix: kill the coordinator and the mesh rises again, Demo B). Capital N so
  it reads as "Phone" and not as a misspelt "Phoenix". Only the display name changed (launcher label, in-app brand,
  README, notification); the package id `dev.snh26.devicemesh`, code names and the problem statement name stay.
- **Icon = in-app logo:** a phoenix rising, drawn as a mesh (nodes = phones), with a crest, beak and flame tail, orange
  on graphite. The participant made concept sketches with AI image generators; they were redrawn by hand as coordinates
  (no generated pixels are used). One geometry in `tools/make_icon.py` renders every launcher size (legacy, adaptive with
  a monochrome layer for themed icons, splash) and generates `ui/logo_geometry.dart`, which the app paints from. The
  join QR code carries the logo in its centre (error correction H, logo ~5 % of the area; decoded fine at 30 % scale).
- **Motion, kept small:** the logo draws itself once on the welcome and start screens; their parts fade in staggered;
  tabs fade through (220 ms); the busy strip slides open instead of jumping; the QR scanner has corner brackets, a sweeping
  scan line, a red flash for a wrong code and a green tick before it closes. Everything is off when Android's "remove
  animations" setting is on.
**Why:** judges see the icon, the first screen and the scan in the first seconds of the video. Motion only where it
explains something (what is loading, that a scan worked, which tab you are on), not decoration.
**Gave up:** a lottie/rive animation library (another dependency to disclose and explain, for little gain).

---

## D-021 — Relay ("one bar of signal"): an outbox on the coordinator, real SMS from whichever phone has signal
**Date:** 4 Dec 2026 (feature #10, the last feature: after it, only testing, recording and polish)
**Decision:**
- Any phone posts a *check-in* or an *SOS* (optional text, its position, the number to text). The message goes to an
  **outbox on the coordinator** (`relay/Relay.kt`, `Outbox`), not into the job queue: a message may wait minutes for
  signal, and the one-job-at-a-time slot must not be held that long.
- A phone offers to text only if its owner switched on "Send texts for the group", the SMS permission is granted and it
  is registered on a mobile network (Android service state). It advertises this as the `sms` capability in its
  heartbeat, like `fetch` for internet. The coordinator gives each waiting message (SOS first, then oldest) to such a
  phone; the phone sends a **real SMS** (`SmsManager`) and confirms when the radio says "sent".
- **Handover:** if the sender reports a failure (e.g. "no signal"), goes silent for 60 s, or drops out of the mesh, the
  message goes back to waiting and the next phone with signal sends it, preferring a phone that hasn't failed it.
- **Failover:** each phone keeps its own messages until the board shows them sent and posts them again (same id) to a new
  coordinator after a failover or a reconnect. A phone asked twice for the same message texts it once.
- **Privacy:** the number travels only to the phone that sends the text; it is never broadcast, shown on other phones or
  logged (logs carry ids and lengths only). Positions are shared only inside the group, from posted messages, in memory,
  and gone when the session ends. Location and SMS permissions are asked only when Relay is used. Texting is off until
  the owner turns it on, and it uses their SIM (normal SMS charges).
**Why:** the problem statement lists *intermittent connectivity*; nothing else in the app shows it. SMS (not a push
service or the share sheet) because it needs only a bar of mobile signal, no data, reaches any phone, and the handover
can happen without anyone tapping.
**Gave up:** multi-hop relaying (Nearby runs as a star around the coordinator; on a table every phone is in range anyway).
Exactly-once delivery: a sender that texts and then vanishes before confirming may cause a second text, which is better
than a lost SOS. A map with tiles (needs internet): positions are a list with distance and accuracy instead.
Delivery receipts from the recipient's handset (can take minutes): "sent" is when the radio handed it to the network.
**Tested:** `RelayTest` (11 JVM tests, `env=fake`): sent through the only phone with signal, waits with no signal and
goes out when a phone gets it, handover when the sender loses signal or vanishes, no double text on a repeated request,
repost after the coordinator dies, a phone can't post as another, the number never reaches the board, SMS format.

---

## D-020 — Photo triage: blur faces on the sending phone, explainable rules, report via the share sheet
**Date:** 4 Dec 2026 (plan v2 #4)
**Decision:**
- *Privacy first:* with "Blur faces" on (default), the phone that took or picked the photos finds faces and
  pixelates each one, box grown by 25 %, about 6 blocks across, before anything goes on the radio (`FaceBlur.kt`).
  Fail closed: if detection fails, nothing is sent. The screen shows the blurred copy that actually left the phone.
- *Detectors:* ML Kit face detection through Google Play services (accurate mode, minimum face 5 %), with Android's
  built-in `android.media.FaceDetector` as the fallback when Play services hasn't got the model (finds only roughly
  frontal faces). The BENCH line says which one ran (`detector=mlkit|android`).
  - Not the bundled `com.google.mlkit:face-detection:16.1.7`: tried first, and its native code aborted the whole app
    when ML Kit Translation initialised in the same process ("Check failed: previous_init_google_state ==
    BEFORE_INIT_GOOGLE", emulator, 4 Dec).
  - Not Play services alone: on the test emulator (no Google account) Play services skipped the optional face module
    ("Ignoring optional dynamite feature vision.face"), so blurring must not depend on that download. The manifest
    still asks for it at install time.
- *Triage:* fixed rules in mesh-core (`Triage.kt`, JVM-tested) on top of the existing labels + text: distress words
  (HELP, SOS, TRAPPED, ...) or a hazard with people → urgent; a hazard label (fire, smoke, flood, rubble, ...) or a
  warning sign (DANGER, ROAD CLOSED, ...) → high; else nothing found. Words match whole words only.
- *Report out:* a plain-text summary (photo numbers + reasons, no images, faces or location) sent through Android's
  share sheet (SMS / any messenger) when the user taps "Send report".
**Why:** rules explain every decision in one line and run anywhere in microseconds, with no extra model to justify.
Blurring at the source means no other phone ever holds an identifiable face. The share sheet needs no extra library
and nothing leaves the phone without a tap.
**Gave up:** a trained disaster classifier (ML Kit's general labels miss hazards it has no label for; the reason
always says what matched). Auto-relaying the report through the phone with internet: there is no real recipient
service to post to, so the user picks the app. Pixelation is not cryptographic anonymisation.
**Measured:** `photo_blur_ms` BENCH line per batch. Emulator (env=sim, 3 synthetic sign/landscape images, no faces):
fallback detector ran, 3 photos prepared in 4644 ms, 1 urgent + 1 high found. Blurring a real face is still to be checked on a phone.

---

## D-019 — UI/UX revamp: graphite + signal orange, onboarding + four tabs, accessibility built in
**Date:** 4 Dec 2026 (participant's choices: colours, dark-first theme, fonts, structure)
**Decision:** Replace the development-style screens with a production design system (`app/lib/ui/`).
- *Look:* graphite neutrals with one signal-orange action colour; dark first, with a light theme in Settings
  (Dark / Light / System, remembered). Manrope for UI text, Roboto Mono for numbers and codes; both bundled (offline).
  The simulator banner uses a violet "info" tone, never orange, so it can't be confused with an action.
- *Structure:* first launch shows a 3-step welcome (what it is, permissions and radios, name this phone). Outside a mesh,
  a start screen offers Start a mesh, Scan QR, Enter code and the simulator; rarely used options are folded under
  Advanced. In a mesh, four tabs: Home (status, things that need you, use-case tiles), Mesh (QR invite with a
  full-screen mode, approvals, live diagram, a card per phone with a ⋮ menu), Activity (timeline, jobs, what ran here)
  and Settings (trust controls, plugins, theme, diagnostics, about and licences).
- *UX fixes:* leaving or ending a mesh asks first; status always has words or an icon, not just colour; disabled tiles
  say why; plurals; long names and 200 % text wrap instead of overflowing; the scanner (QR join was too slow on a budget
  phone in the 3 Dec session) uses 720p + auto-zoom, a framed target, torch, and an "Enter the code instead" fallback.
- *Accessibility:* every text/background pair meets WCAG AA in both themes (checked with a script: lowest 4.6:1);
  phone colours meet 3:1 against both themes' surfaces; touch targets ≥ 48 dp; screen-reader labels for diagrams, codes
  (read digit by digit), the QR code and live status (live regions); layout tests render every main screen in both themes
  at 100 % and 200 % text size and fail on any overflow.
- *Illustrations:* infographic-style art for each use case (tile headers and screen banners), the welcome and start
  screens and trust controls, drawn in code (`ui/illustrations.dart`): sharp at any size, no image files, theme-aware, and
  using the same phone colours as the live screens. Decorative, so hidden from screen readers.
- *Copy:* helper text cut to one line wherever it explained the implementation instead of helping the user.
**Why:** Judging is remote, so the video and how the app looks carry most of the score; the app has to look and behave
like a finished product, and be usable by everyone.
**Trade-offs:** About 1.1 MB of bundled fonts; theme and onboarding state are stored through the native channel instead
of a preferences package (one less dependency).

## D-018 — Join by QR code: the QR holds the pairing code
**Date:** 3 Dec 2026
**Decision:** Feature #7. The coordinator's screen shows a QR code with `devicemesh:join?code=<pairing code>&mesh=<name>`.
"Join by QR code" on another phone scans it (mobile_scanner with ML Kit's barcode model bundled in the app, so it works
offline), fills in the code and joins as a worker. Anything that isn't a DeviceMesh join code is ignored.
**Why:** Typing a 6-digit code on 4 phones is slow and error-prone in a demo. The QR adds no new secret and no new
trust: it is exactly as private as the code already on that screen, and with approval on, the coordinator still taps
Approve for each phone after comparing the 4-digit check code.
**Trade-offs:** Anyone who can photograph the coordinator's screen can get the code, just as they could read it. The
scanner adds ~7 MB to each APK (bundled barcode model); the unbundled Play-services variant is smaller but needs a
download, which defeats the offline goal.

## D-017 — Trust controls: the owner's rules are checked on the phone; the coordinator only sees "paused"
**Date:** 3 Dec 2026
**Decision:** Feature #9.
- *Pause rules (`TrustPolicy`, checked on the phone at every heartbeat):* paused by the owner, only while charging,
  battery below a floor (default 15 %, not while charging), or too hot (Android thermal status SEVERE or worse). The
  phone keeps advertising its abilities but sends `Capabilities.paused` with the reason; the scheduler never gives a
  paused phone work, and "Why this phone?" shows it as "paused: <reason>". Tasks already running finish.
- *CPU cap:* a duty cycle. After a task that took T ms, the phone rests T × (100 − cap) / cap ms. The rest counts in the
  time it reports, so the scheduler learns it as slower and sends it proportionally less: no special case. When the phone
  is warm (thermal MODERATE) the cap drops to at most 50 %.
- *"What ran on my phone":* every task executed on the phone (worker or the coordinator's own compute) is logged with
  kind, duration and outcome; inputs and results are not kept.
- *Mic/camera in use:* while a task using the microphone (listening, room snapshot) or camera runs, a red bar is shown
  on every screen of the app (in addition to the timeline notice from #6).
- *Remove:* the coordinator can remove a phone. It is told it was declined, its tasks move to other phones, and its name
  is banned for the session. The ban list travels in the roster, so a coordinator that takes over keeps it out too.
**Measured (env=fake):** with a 25 % cap, B ran 9 of 40 tasks vs 31 on A, and the scheduler learned B's time as
~800 ms against 200 ms of real work.
**Trade-offs:** Bans are by phone name: a phone renamed to something else is a new phone (it still needs approval when
approval is on). The thermal rules use Android's own status levels; the exact temperatures depend on the phone.

## D-016 — Live task chart and "Why this phone?": explanations recorded at decision time
**Date:** 3 Dec 2026
**Decision:** Feature #8. When the coordinator assigns a task, it records a `Why`: the rule that decided (earliest
estimated finish, the only capable phone, pinned stage, survey, backup copy, retry after a failure) and, for every
online phone, its estimated finish (tasks queued + this one, × its average time for that kind) or why it couldn't take
the task (no such ability, not responding, failed this task, pinned elsewhere, queue full). It travels with the result
(`StageDone`, and `ItemResult` for a job submitted from another phone) together with when the task was first sent.
The app draws one lane per phone: a bar from "sent" to "result", solid for the compute time the phone measured, light
for queue + radio. Tapping a bar or a fractal tile opens the explanation. The chart is fed by a task log on the engine
(`TaskLog`), so it has every task even if the screen is rebuilt mid-job.
**Why:** Built from the numbers the scheduler used at that moment, it explains the real decision, including the odd
ones (e.g. a slow phone getting an early tile because no speeds were known yet and the others' queues were full).
That is more honest and more useful to judges than a story made up afterwards.
**Trade-offs:** Times are relative to the coordinator's job start; for a job resumed after a failover, the new
coordinator's run starts at 0 again. Results handed over after a failover have no bar start (shown as handed over).
The explanation adds ~1 short string per phone per task to the result (a few hundred bytes).
Also fixed on the way: a worker ignores a late resend of a task that already failed on it (it would only fail again).

## D-015 — Plugin marketplace: share over the mesh, every phone checks for itself, consent by publisher fingerprint
**Date:** 3 Dec 2026
**Decision:** Feature #5, built on D-013.
- *Sharing:* a plugin package (manifest + WebAssembly + ECDSA P-256 signature) travels as a `PluginOffer` frame inside
  the existing encrypted links: worker → coordinator, which passes it to every other phone with the sender's
  authenticated name. Any phone can share a plugin it has, unchanged, so the original publisher's signature stays valid.
- *Checks on every phone (`PluginShelf.check`), before the user sees anything:* well-formed package and a plain id (it
  becomes a file name); code matches the manifest hash; valid signature; sandbox rules (no imports, required exports,
  memory maximum ≤ 16 MiB); no downgrade; no replacing a plugin from a different publisher. The relaying phones,
  including the coordinator, are not trusted.
- *Consent:* a plugin that passes is shown with what was checked and its publisher fingerprint. Installing trusts that
  publisher (shown as "new publisher: compare with the publisher's screen"). Later versions from a trusted publisher
  still ask. Declining means the phone never advertises the ability, so the scheduler sends it none of those tasks.
- *Ability:* an installed plugin adds the task kind `plugin.<id>` to the phone's capabilities (sent with every
  heartbeat), so scheduling needs no new code. Removing it takes the kind away again.
- *Publishing:* each phone has its own publisher key in the Android Keystore (never leaves the phone, not in the repo).
  For the demo, the catalog is the plugins built into the app (`plugins/*/plugin.wat`): any phone can sign and share
  them. Plugins: Mandelbrot (same picture as the built-in renderer), Julia set (a fractal the app itself cannot draw,
  so the new ability is visible), plus two security demos (one asks for network access, one never stops).
- *Failing tasks:* a task that throws (e.g. a plugin crashed or ran over its 10 s limit) is reported with `TaskFailed`
  and retried on another phone. If it fails on 2 different phones (`MeshConfig.maxTaskFailures`), the job stops with
  that error: then it's the code, not the phone. Before this, an executor exception was not handled.
**Measured:** env=fake: Julia job (8 tiles) on the phones that accepted it, byte-identical to a Kotlin reference; the
phone that declined ran 0 tiles. Runaway plugin: job stopped after 2 phones with "plugin ran longer than … ms", and the
next job ran normally. env=sim (emulator): see RESULTS.md.
**Trade-offs:** A plugin's input format is fixed for now: every plugin is a fractal-tile renderer (same input as the
Mandelbrot plugin). Trust is per publisher key, with no revocation list. A phone joining after a share doesn't get the
offer (share again). In simulator mode the simulated phones share this phone's WebView, so a runaway plugin stops all
of them at once.

## D-014 — Failover: roster with a line of succession, takeover in turn, jobs from any phone
**Date:** 2 Dec 2026
**Decision:** Feature #3. The coordinator is no longer a single point of failure.
- *Roster:* every second the coordinator sends each admitted phone the line of succession (`Succession.order`: enough
  power first, i.e. charging or battery ≥30 %, then CPU cores, then RAM, then name). It doubles as the coordinator's
  heartbeat: a worker that hears nothing for 5 s treats the coordinator as gone, even with no disconnect reported.
- *Takeover in turn:* each phone waits `3 s grace + place in line × 6 s`, looking for the old or a new coordinator
  meanwhile. If it finds none, it becomes coordinator itself (`MeshNode` turns its Worker into a Coordinator on the same
  transport, term + 1). There is no voting: every phone follows the same list from the last roster. The grace period
  means a dropped link alone (the coordinator is fine) leads to a rejoin, not a second coordinator.
- *Admission:* the new coordinator lets in the phones from the old roster without approval taps (they were approved
  already). Unknown phones still need approval.
- *Jobs from any phone:* a worker can submit a job (`SubmitJob`). Results stream back to it (`ItemResult`, with the phone
  that computed each one), and it keeps them. After a takeover it resends only the missing items, under their original
  item numbers.
- *Nothing computed twice:* workers keep finished results through the outage (deleted after 60 s if no coordinator
  returns). On the first task of a job from the new coordinator, a worker hands over every result of that job it holds.
**Measured (env=fake, 3 workers):** coordinator death → new coordinator with all phones in **8.2 s** (5 s detection
+ 3 s grace + rejoin). A 24-tile job killed at 12/24 finished correctly; the surviving phones computed exactly 24 tiles,
10 of them handed over from the outage. Earlier benchmarks are unchanged within noise (8,236 vs 8,230 ms).
**Trade-offs:** Split brain is possible if the mesh is partitioned for longer than the grace period. Each side then has
a coordinator, and they don't merge (documented, not handled). A job submitted by the coordinator itself dies with it,
because the submitter holds the job; for the demo, the job is started on a worker. Failover takes ~8 s, chosen over
faster detection that would cause false takeovers on jittery links (Phase 6 saw 6 s heartbeat gaps).

## D-013 — Plugins (#5): WebAssembly in the WebView, validated by Chicory, signed with ECDSA P-256
**Date:** 2 Dec 2026 (after the WebAssembly spike, see RESULTS.md)
**Decision:** Go for real plugins rather than the fallback (signed recipes).
- *Runtime on phones:* the system WebView's WebAssembly engine, off-screen, with network/file/content access off and the
  module instantiated with no imports. It is JIT-compiled: 10–19 ms per test tile vs 6–8 ms for built-in Kotlin, on the
  emulator.
- *Validator and JVM runtime:* Chicory, a pure-Java WebAssembly interpreter. It parses every plugin before install
  (rejects any import, missing `memory`/`alloc`/`run` exports, or a memory maximum above 16 MiB) and runs the plugins in
  JVM tests. It is not used to run plugins on phones: about 1,000× slower than Kotlin on the emulator.
- *Calling convention:* bytes in, bytes out (`alloc(len)`, `run(ptr, len) -> (outPtr << 32) | outLen`), a fresh instance
  per task.
- *Limits:* memory via the module's declared maximum (which the WebView enforces); time via killing the WebView's renderer
  process (Android 10+, which covers all three phones), handled so the app survives.
- *Packages:* manifest + code + ECDSA P-256 signature (built into Android 12, unlike Ed25519). A phone installs only from
  publishers it trusts, shown as a fingerprint and confirmed by the user.
**Why:** Native speed matters for a compute mesh, and the WebView is on every phone. The sandbox rests on WebAssembly's
own isolation plus "no imports", which is simple to explain and to check.
**Trade-offs:** All WebViews in the app share one renderer process, so killing it stops every plugin running at that
moment (they are retried). Plugin authors must write WebAssembly (WAT, or any language that compiles to it). Behaviour
depends on each phone's WebView version (updated through Play).

## D-012 — Sensing mesh: "survey" jobs (every phone answers for itself), synced capture by half-RTT offsets
**Date:** 2 Dec 2026
**Decision:** Feature #6 adds `Coordinator.survey(id, kind, inputFor)`: one task per capable phone, each pinned to that
phone. If the phone leaves, its answer is reported missing and never redone elsewhere, because another phone's reading or
photo would be wrong. Survey tasks never get backup copies. On top of it:
- *Room snapshot:* every phone samples mic level (dBFS, uncalibrated, so it compares places rather than measuring loudness),
  light (lux), shaking (std dev of acceleration) and battery for 2 s. A summary names the loudest, darkest, moving and
  low-battery phones.
- *Remote camera:* a CameraX photo on a chosen phone, scaled to ≤1024 px, with the camera closed right after.
- *Synced capture:* the coordinator pings each camera phone (best of 3), then tells each one to shoot `lead − RTT/2` after
  its command arrives (lead 3 s, enough to open a camera). Each phone reports `lateMs`, i.e. how much longer than the
  lead its camera took to open.
- *Privacy:* a phone adds a timeline notice every time the mesh uses its mic or camera; noise keeps only the level.
**Why:** The PS example is phones contributing different hardware (camera, mic, sensors) to one app; a survey is the
missing shape next to "split work" and "pipeline". Half-RTT offsets are the simplest clock sync that needs no
shared clock and works over the existing ping.
**Trade-offs:** The real spread between photos can't be measured from inside the mesh (no shared clock). The simulator
measures it exactly in virtual time (9 ms with offsets vs 296 ms without, env=fake). On phones it needs an outside
reference, e.g. all cameras photographing a millisecond timer. Offsets assume symmetric links. In simulator mode the
simulated phones share one mic and one camera and take turns, so they report late shots; that's a simulator artefact.

## D-011 — Live interpreter: Vosk + ML Kit Translation + Android TTS, models bundled, synthetic self-test
**Date:** 2 Dec 2026
**Decision:** Feature #2 is a 4-stage pipeline (D-010): listen (pinned mic phone) → speech-to-text (Vosk) → translate
(ML Kit, on-device) → speak (Android TextToSpeech, pinned speaker phone), Hindi ⇄ English, all offline. Vosk's small
Hindi and English models are bundled in the APK (participant's choice) and fetched at build time by `tools/fetch_models.py`
(zip paths checked; not committed). ML Kit translation models can't be bundled, so each phone downloads them once from
an in-app button. Each ability is advertised only when it's really ready on that phone (mic permission granted, model
unpacked, translation downloaded, TTS voice present). The mic stage records one sentence with simple energy-based
silence detection (noise floor × 2.5, 300 ms pre-roll, stop after 0.9 s of quiet). A self-test feeds a SYNTHETIC
sentence (the mic phone's own TTS rendered to PCM, marked `synthetic`) through the real pipeline, so every phone's part
can be checked without anyone speaking. The engine side (stages, data format, listening loop, failure behaviour) is
tested on the JVM with fake audio/ML (`InterpreterTest`).
**Why:** Vosk is the mature fully-offline recogniser with Hindi and Apache-licensed small models; ML Kit Translation and
Android TTS are free and on-device. Language-specific abilities mean the scheduler routes Hindi audio only to a phone
that has the Hindi model.
**Trade-offs:** Per-CPU APKs are ~150 MB (models ~86 MB + native libraries); a universal APK would be ~244 MB, so builds
use `--split-per-abi` and `tools/install_all.ps1` picks the right one. The mic phone must have the app open (Android blocks
background recording without a microphone foreground-service type). Small-model accuracy is limited (Vosk publishes
~21–25 % word error for small Hindi), so short, clear sentences work best.
**Changes after the first emulator run (2 Dec, simulator mode on a dedicated 12 GB AVD):**
- *Every stage can be pinned, plus a "Spread across phones" button.* With one sentence at a time, the scheduler gave all
  free stages to the fastest phone. That's right for speed, but it hid the split the feature exists to show. Spread gives
  each stage its own phone (this phone listens, the hardest-to-place stage is filled first). Unpinned is still the default.
- *Models are warmed up once ready.* The first sentence took ~31 s cold vs ~4.6 s warm on the emulator (speech-to-text
  19.5 s → 3.1 s). A throwaway request at start-up moves that cost off the first real sentence.
- *TTS languages are checked once, not on every heartbeat.* `isLanguageAvailable()` switches the shared engine's language,
  and calling it at 2 Hz broke a self-test synthesis (30 s timeout). TTS return codes are now checked, and start-up retries
  up to 3 times, because a frozen TTS engine on a busy phone timed out once.
- *English self-test sentence changed to "Please call a doctor".* The small English model heard the synthetic "Where is the
  drinking water?" as "whereas the drinking water".

## D-010 — Every job is a pipeline; stages need different abilities, can be pinned, and overlap
**Date:** 2 Dec 2026
**Decision:** The Coordinator now runs pipelines: items flow through a list of `Stage(kind, pinTo, idempotent)`, and the
output of stage n is the input of stage n+1. Task id = item × stages + stage, so a plain job is simply a one-stage
pipeline and every existing use case and test is unchanged (benchmarks identical: 5006 ms, 8230 ms). Next-stage tasks go
to the front of the queue, so items finish early while later items fill earlier stages (pipeline parallelism). Streams
(`openPipeline`/`push`/`close`/`abort`) accept items over time for live input. A pinned stage runs only on its phone, waits
while that phone is SUSPECT, and falls back to any capable phone if it dies (`PinFallback` event). Pinned and
non-idempotent stages never get backup copies, so audio is never recorded or played twice. Workers cap their result cache
at 64, since a stream sends no JobDone until it closes.
**Why:** The PS's own example is phones contributing different abilities (camera, mic, network) to one app. Data
splitting alone never showed that. Pipelines also unlock the live interpreter (feature #2).
**Trade-off:** One job at a time still: while a stream is open (e.g. the interpreter), other use cases wait.

## D-009 — Simulator mode inside the app, always labelled; log-scaled fractal colours
**Date:** 1 Dec 2026
**Decision:**
- "Try the simulator" starts a coordinator whose transport is the in-process FakeNetwork, with 3 simulated phones
  (Sim-Fast 1×, Sim-Mid 1.5×, Sim-Slow 4× slower; only Sim-Fast has "internet"). Tasks really run on this phone's CPU;
  `SlowedExecutor` stretches each simulated phone's time by its factor, and links get latency/bandwidth in the range the
  spike measured. Each simulated phone has an airplane-mode button (silent kill, then revive and rejoin).
- Every simulator screen shows an amber **SIMULATED** banner and every BENCH line says `env=sim`. Emulator runs say
  `env=emulator`, and only real phones say `env=real`.
- The coordinator screen shows a live mesh view, a plain-language event timeline built from Coordinator events, use-case
  cards with live capability hints, and recent jobs with a per-phone share bar.
- Fractal pixels encode a log-scaled escape band (StrictMath, so it's bit-identical on every phone) instead of `n mod 255`,
  and the app maps bands to one smooth gradient.
**Why:** Judging is likely remote, and the UI must be demonstrable and testable without 3 phones in hand. The same
Coordinator/Worker code runs in both modes, so the simulator also shows failure handling on demand. Labelling is
non-negotiable under the rules (no passing simulated results off as measured).
**Trade-off:** Simulated phones share one CPU, so their timings are illustrative only. The timeline keeps the last 80 lines.

## D-008 — Security: per-link AES-GCM from a pairing code, approval of joiners, data minimisation, adaptive detector
**Date:** 1 Dec 2026
**Decision:**
- *Keys:* pairing code → PBKDF2 (20k iterations, **random salt per session**) → session key → HMAC with both phones'
  random nonces → **per-link key**. Each frame is AES-256-GCM with nonce = (direction, sequence number). The receiver keeps
  a 64-frame replay window per link (checked only after authentication).
- *Handshake:* coordinator sends OFFER (salt, nonce) on connect; worker answers JOIN (its nonce + encrypted Hello). If the
  Hello doesn't decrypt, it's a wrong pairing code: the phone is told once and disconnected, and stops retrying.
- *Approval (on by default in the app):* an authenticated phone waits until the coordinator's user taps Approve. Both phones
  show a 4-digit verification code derived from the link key, so the user knows which physical phone is asking (names are
  self-declared). A phone approved earlier in the session is re-admitted after a drop without another tap.
- *Data minimisation:* workers keep results only until JobDone (resend on loss without recomputing), drop all queued and
  running work and cached data when the coordinator is lost, and show what they hold. The coordinator deletes image_picker's
  photo copies when they leave the screen. Logs never contain task data or the pairing code.
- *Fewer false "dead" calls:* PeerLost no longer kills a connected phone; any authenticated frame counts as liveness; a
  SUSPECT phone is pinged before the verdict; the suspect threshold is 2× the phone's recent peak heartbeat gap (decaying
  2 % per beat), never below the fixed 3 s / 5 s and capped so DEAD comes within 10 s.
- The app's default pairing code is random (6+ digits), not a fixed value.
**Why:** The PS asks for security controls; the spike's HMAC codec had a fixed salt, no confidentiality and no replay
protection (noted as limits in its own comments). The detector change targets the measured Pixel behaviour (RTT p95 1.5 s).
Only the JDK's `javax.crypto` is used: no new dependency, standard primitives, easy to explain.
**Trade-offs / limits:** A short code shared out loud can be brute-forced *offline* by someone who records a handshake
(a PAKE such as SPAKE2 would fix that; out of scope). Approval mitigates someone who merely knows the code. On jittery links
detection can take up to 10 s instead of 5 s (speculation still copies a SUSPECT phone's tasks after 3 s). No forward secrecy
beyond per-session salts. Nearby Connections also encrypts its own link underneath; we don't rely on it.

## D-007 — Typed tasks + capability negotiation; gateway is allow-listed, not a proxy
**Date:** 1 Dec 2026
**Decision:** Every job has a kind. Each phone advertises the kinds it can run *right now* in every heartbeat (FETCH only
while it has validated internet; LABEL only if ML Kit started), and the scheduler only assigns a task to a phone listing its
kind; a job with no capable phone waits and resumes when one appears. Gateway requests are typed (weather, internet check):
no raw URLs on the wire, URLs are built on the gateway, HTTPS to two allow-listed hosts only, no redirects, 16 KB cap.
**Why:** Capability exchange is in the PS's expected outputs and makes the "Phone D provides network" example real. Letting
any mesh member fetch arbitrary URLs through someone's phone would turn it into an open proxy.
**Trade-off:** Only the coordinator submits jobs (a worker can't ask for weather itself yet); new gateway request types need code.

## D-006 — Scheduler: earliest-estimated-finish + tail re-execution; coordinator computes
**Date:** 1 Dec 2026
**Decision:** Workers report compute time per task; the coordinator keeps a moving average per phone and gives each task to
the phone with the earliest estimated finish ((held tasks + 1) × average). When the queue is empty, an idle phone takes a copy
of the in-flight task expected to finish last (or one held by a SUSPECT phone); first result wins, the other is cancelled.
The coordinator phone also computes. Retry timeouts scale with each phone's measured speed (min 5 s).
**Why:** The spike's real run was 7.6 % slower than the Pixel alone because equal treatment let a 4×-slower phone hold up the
tail and the coordinator sat idle. The simulator reproduces that and shows the fix (RESULTS.md, Build results, Phase 1).
**Trade-off:** Speculative copies cost some duplicate work and bandwidth; a stalled phone now gets its work copied at
SUSPECT (3 s) instead of DEAD (5 s), which also hides brief radio stalls.

## D-005 — Use cases: fractal renderer + internet gateway first, offline photo analysis as hero
**Date:** 1 Dec 2026
**Decision:** Demo three use cases in this order: A. mesh fractal renderer, B. shared internet gateway, E. offline photo
analysis (ML Kit labelling + text recognition). Build plan in `docs/PLAN.md`.
**Why:** A makes partitioning and migration visible in seconds; B shows capability negotiation using the PS's own example
("Phone D provides network"); E answers "why not the cloud?" with a real offline, privacy-preserving use (field teams,
disaster survey). Together they cover every expected-output bullet of AD-04.
**Trade-off:** Three workloads instead of one; considered and not chosen: room sensing map, mesh backup, document-only scanner,
video compression (stitching risk too high for the time left).

## D-004 — Spike code becomes the baseline; LifeCache and the spike app are removed
**Date:** 1 Dec 2026
**Decision:** Keep `mesh-core` (tested engine) as the baseline. Delete everything LifeCache (modules, spike doc, downloaded
Gemma model) and the Kotlin/Compose spike app `mesh-app`, whose Nearby transport, permission and radio code moved into the
Flutter app. Spike-day plan deleted; the DeviceMesh spike plan is archived in `docs/spikes/`. Git history starts after this cleanup.
**Why:** One project, one app to build, demo and explain. The spike numbers stay in `docs/spikes/RESULTS.md` as evidence.
**Trade-off:** No git history of the spike itself; RESULTS.md and these decisions are the record.

## D-003 — Android only
**Date:** 1 Dec 2026
**Decision:** The Flutter app targets Android only.
**Why:** Nearby Connections and the native engine are Android; all test phones are Android.
**Trade-off:** No iOS. An iOS node would need its own native engine (stated as a limitation).

## D-002 — Flutter UI on top of the Kotlin engine
**Date:** 1 Dec 2026
**Decision:** All UI in Flutter. All mesh logic stays in Kotlin: `mesh-core` (pure JVM) plus a thin native layer
(NearbyTransport, MeshEngine, foreground MeshService) in the Flutter app's Android side, bridged by one MethodChannel
(commands) and one EventChannel (state JSON). mesh-core is consumed via a Gradle composite build, not copied.
**Why:** Keeps the code that the spike tested and measured (16 JVM tests, real-phone numbers) instead of rewriting it in Dart,
and avoids depending on a community Nearby plugin. Flutter gives a faster path to a polished UI.
**Trade-off:** Two languages to explain; the bridge is an extra layer. The Flutter template pins AGP 9.0.1 / compileSdk 36,
so `androidx.core` is held at 1.18.0 (1.19 needs AGP 9.1 + SDK 37).

## D-001 — Chosen problem statement: DeviceMesh (SNH-AD-04)
**Date:** 1 Dec 2026
**Decision:** Build DeviceMesh. LifeCache (AD-05) is dropped without a spike.
**Why:** The participant preferred this problem statement. Spike A evidence (`docs/spikes/RESULTS.md`):
M1 core on a fake network retired (failover detected in 4.8 s, 2.87× simulated speed-up, survives 10 % drop);
M2 three real phones stable for 10 min with 0 % ping loss once wireless adb was off;
M3 partially retired: the same engine ran unchanged over Nearby, produced identical results, survived a mid-job kill
and rejoined automatically.
**Trade-offs accepted:** No measured comparison with LifeCache (the D-000 plan is not completed). Known open risk: the real
mesh was 7.6 % *slower* than the Pixel alone (51.8 s vs 48.2 s) because the scheduler ignores per-phone speed. Fixing that
(speed-aware scheduling, coordinator computes too, tail re-execution) is the first build priority.

---

## D-000 — Spike both candidates before choosing
**Date:** 30 Nov 2026
**Decision:** Run a 3–4 h spike on each of DeviceMesh (AD-04) and LifeCache (AD-05) on 1 Dec, then choose with a weighted matrix.
**Why:** Both have high ceilings with different risks (physical multi-device networking vs on-device LLM + data fusion).
Measured evidence beats guessing. DeviceMesh uses a fake network so core logic can be developed and tested without phones.
**Trade-off:** Costs most of day 1 of 6.
