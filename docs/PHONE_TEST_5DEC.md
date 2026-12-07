# Real-phone test session — 5/6 Dec 2026 (the 5 Dec features)

The five features added on 5 Dec (searchable PDF, group chat and files, saved groups, synced speakers, extended range)
have run only on the laptop (`env=fake`) and the emulator's simulator (`env=sim`). This session runs the four that are
tested on phones. **Extended range (multi-hop) is not part of this session** (participant's decision): leave the
*Extended range* switch **off** on every phone.

**Time:** about 1 hour. **Rule:** don't fix code mid-session; note it and move on. After each section, paste the summary
that `collect_logs.ps1` prints plus what you saw (pass / fail, anything odd). Claude fills in the numbers.

**Condition to record with every number:** the Pixel 8 is on wireless adb.

---

## 0. Before you start (~15 min)

### 0.1 Build and install
```powershell
cd app; flutter build apk --release --split-per-abi; cd ..
```
```powershell
powershell -File tools/install_all.ps1
```

### 0.2 Serials (same as 4 Dec) and a clean log
```powershell
$P="adb-46211VDJH00184-2kU5AA._adb-tls-connect._tcp"; $M="R9ZW800F19Z"; $A="RF8N61FF4AX"
```
```powershell
adb -s $P logcat -c; adb -s $M logcat -c; adb -s $A logcat -c
```

### 0.3 Start the group
Pixel: **Start a mesh** (random pairing code, approval on). M04 and A31: **Scan QR**, then approve both on the Pixel.
All three phones' volume at about 70 %, phones side by side on a table.

---

## 1. Synced speakers — 20 min

**1a. Metronome.** Pixel: Home → **Synced speakers** → **Metronome**. Wait about 10 s (the 1.3 MB track goes to each
phone), then **Play on every phone**.
- Listen: do the three phones click together? Note *in step / slight echo / clearly apart* at the start and after 30 s.
- On the Pixel's screen, *In step* lists each phone's ms number. Note them after about 10 s and after about 30 s.
- Let it loop for 2 minutes (the track is 30 s, so this crosses the loop point four times).

**1b. Restart together** twice, noting the same things each time (3 runs in total).

**1c. Your own audio file.** **Choose audio**, pick a song (under 8 MB), wait about 15 s, **Play on every phone**.
Note what you hear. Then **Stop on every phone**.

**Optional, gives a real acoustic number:** during 1a, record 20 s on a 4th device (a voice recorder) placed the same
distance from all three phones, and send the file. Claude can measure how far apart the clicks really are, including each
phone's speaker delay, which the on-screen numbers leave out.

```powershell
powershell -File tools/collect_logs.ps1
```
Looks for: `speaker_start_late_ms`, `speaker_error_ms` (with `speed=` and `seeks=`), `clock_offset_ms` (the clock
estimate and its round trip).

---

## 2. Searchable PDF — 15 min

Use 3–5 pages of real paper (a handwritten list, a printed notice, a form) in normal room light.

**2a. Mesh.** Pixel: **Document scanner**, *On the mesh*, *Make a searchable PDF* on. **Take photo** of each page (or
take them with the camera first and **Choose pages**). Wait for *Searchable PDF ready*. Note the line under the pages
(time, phones that read text) and the card (pages, words, KB).
- **Open PDF** and use the viewer's search for a word from page 2. Found and highlighted? (pass / fail)
- **Copy text**, paste it into any notes app: is it readable?

**2b. This phone only.** Tap **Scan the same pages on this phone only** and note the same numbers.

**2c.** Repeat 2a and 2b once more (2 runs each way).

```powershell
powershell -File tools/collect_logs.ps1
```
Looks for: `ocr_ms where=mesh|this_phone` (with `readers=`) and `scan_pdf_ms`.

---

## 3. Group chat and files — 10 min

All three phones in the same room (in range).
- M04: Home → **Group chat**, send "test 1". Does it appear on the Pixel and the A31? Note the label (it should say
  *1 hop · direct* or *2 hops via Pixel*).
- A31: attach a photo (paper-clip icon). Does it arrive on both other phones? Tap **Open** on one of them.
- Pixel: in the scanner from section 2, tap **Send to group** on the PDF card. Does the PDF arrive and open on the M04?

```powershell
powershell -File tools/collect_logs.ps1
```
Looks for: `hop_sent` / `hop_delivered` lines with sizes and hop counts (never message text).

---

## 4. Saved group and the drawer cluster — 10 min

**4a. Rejoin.** On all three phones tap **Leave** (Pixel: *Close the mesh for everyone*). Each start screen should show
the saved group card (*Your group* on the Pixel, *<coordinator's name>'s group* on the others) with the code's last two digits only.
Pixel: **Restart the group**. M04 and A31: **Rejoin**. Do they join without scanning? (Approval is still asked.)

**4b. Open straight into it.** On the M04 and the A31 turn on **Open straight into this group**, then swipe the app
away (recent apps). Pixel: leave and **Restart the group**. Now open PhoneNix on the M04 and A31: a 3-second countdown,
then they join on their own? (pass / fail, and seconds from opening the app to *Joined*)

**4c. Clean up:** turn *Open straight into this group* off again on both, so it doesn't surprise you while recording.

---

## Results to fill in

| Section | What you saw | Numbers (Claude, from logs) |
|---|---|---|
| 1a Metronome by ear | | |
| 1a/b On-screen ms (10 s / 30 s) | | |
| 1c Own audio | | |
| 2 PDF search found the word | | |
| 2 Mesh vs this phone | | |
| 3 Chat text / photo / PDF | | |
| 4a Rejoin without code | | |
| 4b Open straight into the group | | |
