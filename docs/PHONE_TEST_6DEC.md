# Phone test, 6 Dec: new jobs, voice messages, relay readiness

Conditions to record with every number: the phone models, **Pixel on wireless adb**, Extended range **off**.
Every job screen has a **This phone only** switch and a compare button: run each job both ways and keep both
`BENCH` lines (`tools/collect_logs.ps1` pulls them).

## 0. Install and form the mesh
1. `cd app && flutter build apk --release --split-per-abi`, then `powershell -File tools/install_all.ps1`.
2. Pixel starts the mesh; M04 and A31 join (QR or code) and are approved.
3. Every feature screen should show the **mesh bar** under its title: "3 phones in the mesh" with three coloured squares.

## 1. Relay (SMS)
1. On **each phone** open Relay. The *This phone* card shows its texting state. If it says SMS permission is missing,
   tap the fix button. If Android shows SMS greyed out: App info → ⋮ → **Allow restricted settings**, then grant it.
2. On the coordinator, the **Phones that can text** card should list every phone as *ready* (or say why not).
3. Number format: **+91 98765 43210** (country code + number) or a plain 10-digit number. Spaces and dashes are fine.
4. Tap **Send a test text** on a ready phone and confirm. Expect the text to arrive on the target phone.
   Then send a check-in from a worker phone and check it arrives.
   The logs contain only ok / error, never the number or the text.

## 2. Transcribe
1. Coordinator: Home → **Transcribe**. Wait until the tile says "3 phones can listen" (the speech models take about
   10 s to load after the app opens; until then the Transcribe button stays off).
2. Record about 2 minutes of speech, or choose an audio file. English, **On the mesh** → Transcribe.
   Expect coloured pieces to appear (one colour per phone), then the full text with timestamps.
3. Tap **Transcribe it again on this phone only**. Note both times from *This session*.
4. Look for: `BENCH ... metric=transcribe_ms ... where=mesh` and `where=this_phone`.

## 3. Video shrink
1. Record or choose a video of **20–40 s, 1080p or lower, under 100 MB** (the app refuses bigger files: the
   coordinator holds the video in memory while cutting it). **Balanced** → Shrink video.
2. Expect "Video ready", sizes before → after and "% smaller". Tap **Play**: check that the picture and sound are fine
   and that there is no jump between segments.
3. Compare on this phone only. Lines: `metric=vshrink_ms where=mesh|this_phone`.

## 4. Photo shrink
1. Pick 10–20 camera photos. **Medium**, blur faces off → Shrink.
2. Expect the total size before → after. Save to gallery and check that one photo opens and has no location info.
3. Compare on this phone only. Lines: `metric=shrink_ms where=mesh|this_phone`.

## 5. Push-to-talk
1. Chat on a worker phone: with the text box empty, **hold the mic**, speak, and let go.
2. The voice note should appear on the other phones; tap play.

## 6. Every other screen (quick look)
Fractal (render, then **Save image**), Photo triage, Sensing, Shared internet, Plugins / scanner, Trust, Speakers:
the mesh bar is visible, and after a job it shows "Last run: N tasks on M phones in X s". Tapping it opens the task chart.
