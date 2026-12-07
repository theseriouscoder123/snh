# Third-party technology & AI disclosure

Required by the SNH'26 rules (§7): disclose significant third-party technologies, APIs, models, datasets and services.
Add a row **the moment** something is introduced.

## AI-assisted development
| Tool | How it was used |
|---|---|
| Claude Code (Anthropic) | Code generation, test writing, debugging help, documentation drafts. All code reviewed and understood by the participant. |
| AI image generation (Google Gemini / OpenAI ChatGPT) | Concept sketches for the PhoneNix logo (4 Dec). Used as a reference only: the shipped logo is redrawn as coordinates in `tools/make_icon.py` and rendered by code; no generated image is in the repo or the app. |

## Libraries, SDKs, APIs, models, datasets
| Name | Version | Purpose | License | Module |
|---|---|---|---|---|
| Kotlin + kotlinx.coroutines | 2.4.21 / 1.11.0 | Language, async + virtual-time tests | Apache-2.0 | all |
| kotlinx.serialization | 1.13.0 | Mesh protocol message headers (JSON) | Apache-2.0 | mesh-core |
| JUnit (Jupiter) | 6.1.3 | JVM unit tests | EPL-2.0 | mesh-core |
| Gradle / Android Gradle Plugin | 9.9.3 (root), 9.1.0 + AGP 9.0.1 (app, Flutter template) | Build | Apache-2.0 | build |
| Flutter SDK + Dart | 3.44.5 / 3.12.2 | App UI (Android) | BSD-3-Clause | app |
| AndroidX Core | 1.18.0 | Notifications, permissions, foreground service helpers | Apache-2.0 | app |
| Google Play services Nearby Connections | 19.5.1 | Phone-to-phone transport | Android SDK license (proprietary, free) | app |
| ML Kit Image Labeling (on-device, bundled model) | 17.0.9 | Use case E: photo labels | ML Kit Terms of Service (free) | app |
| ML Kit Text Recognition v2, Latin (on-device, bundled model) | 16.0.1 | Use case E: text in photos; document scanner `ocr` tasks for the searchable PDF | ML Kit Terms of Service (free) | app |
| ML Kit Face Detection via Google Play services (`play-services-mlkit-face-detection`; model downloaded by Play services) | 17.1.0 | Feature #4: find faces so they are pixelated on the sending phone before a photo goes on the radio. Fallback when the model isn't available: Android's built-in `android.media.FaceDetector` (part of the OS, no library) | ML Kit Terms of Service (free) | app |
| kotlinx-coroutines-play-services | 1.11.0 | `Task.await()` for Nearby / ML Kit calls | Apache-2.0 | app |
| image_picker (Flutter plugin) | 1.2.4 | Use case E: pick photos / take a photo | BSD-3-Clause | app |
| Open-Meteo Forecast API (web service, no key) | v1 | Use case B: weather fetched through the gateway phone. Attribution shown in-app | CC BY 4.0 (data) | app |
| Google connectivity check endpoint (`connectivitycheck.gstatic.com/generate_204`) | — | Use case B: internet check | Public endpoint | app |
| Java Cryptography Architecture (`javax.crypto`: AES-GCM, HMAC-SHA256, PBKDF2; part of the JDK / Android platform) | JDK 17 API / Android 8+ | Mesh security: per-link encryption, key derivation | Platform API (GPL-2.0 with Classpath Exception for OpenJDK; Android: Apache-2.0) | mesh-core |
| Android media APIs (`MediaExtractor`, `MediaCodec`, `MediaMuxer`, `MediaRecorder`, `MediaPlayer`; part of the Android platform, no library) | Android 8+ | Features #16–19: decode audio for Transcribe, cut / re-encode / join video segments for Video shrink, record and play voice messages | Platform API (Apache-2.0) | app |
| Sample photos from Wikimedia Commons (14 images, 1280 px) | downloaded 1 Dec 2026 | Use case E demo input (photo analysis); not committed, credits in `sample_photos/CREDITS.md` | CC0 / CC BY 2.0, 4.0 / CC BY-SA 2.0, 4.0 (per image) | demo |
| Vosk Android (offline speech recognition) | 0.3.75 | Feature #2 live interpreter (hidden 6 Dec) and feature #16 Transcribe: speech-to-text on the phone | Apache-2.0 | app |
| JNA (Java Native Access), Android AAR | 5.18.1 | Required by Vosk to call its native library (pinned to the version Vosk is built against) | Apache-2.0 / LGPL-2.1 (dual) | app |
| Vosk model `vosk-model-small-hi-0.22` (Alpha Cephei) | 0.22 | Hindi speech recognition, bundled in the APK (fetched by `tools/fetch_models.py`, not committed) | Apache-2.0 | app |
| Vosk model `vosk-model-small-en-us-0.15` (Alpha Cephei) | 0.15 | English speech recognition, bundled in the APK (same) | Apache-2.0 | app |
| ML Kit Translation (on-device) | 17.0.3 | Feature #2: Hindi ⇄ English translation offline; language models (~30 MB each) downloaded once per phone by Google | ML Kit Terms of Service (free) | app |
| Android TextToSpeech (platform API) | Android 8+ | Feature #2: speaks the translation; also renders the synthetic self-test sentence | Platform API | app |
| Chicory runtime (Dylibso) | 1.7.5 | Feature #5: pure-Java WebAssembly runtime; validates plugins on phones and runs them in JVM tests | Apache-2.0 | mesh-core |
| Chicory wabt (`wat2wasm` in pure Java) | 1.7.5 | Feature #5: compiles plugin sources (`.wat`) to `.wasm`, build and tests only (not shipped) | Apache-2.0 | mesh-core (test) |
| Android System WebView (platform component) | per phone | Feature #5: runs WebAssembly plugins JIT-compiled, sandboxed (no network/files, no imports) | Platform component | app |
| qr_flutter | 4.1.0 | Feature #7: draws the join QR code on the coordinator's screen | BSD-3-Clause | app |
| qr (Dart, used by qr_flutter) | 3.0.3 | QR code encoding | BSD-3-Clause | app |
| mobile_scanner | 7.5.0 | Feature #7: scans the join QR code with the camera | BSD-3-Clause | app |
| Google ML Kit Barcode Scanning (bundled model, via mobile_scanner) | 17.3.0 | On-device QR decoding, offline | ML Kit Terms of Service (free) | app |
| Manrope (font) | static TTFs, googlefonts/manrope | UI typeface, bundled for offline use | SIL OFL 1.1 | app |
| Roboto Mono (font) | static TTFs, googlefonts/RobotoMono | Numbers, codes and timings | SIL OFL 1.1 | app |
| Pillow (Python imaging) | 12.0.0 | Renders the launcher icon PNGs and `docs/logo.png` from `tools/make_icon.py` (developer tool, not shipped; output committed) | MIT-CMU (HPND) | tools |
| Android SmsManager, TelephonyManager, LocationManager (platform components) | per phone | Feature #10 (Relay): send check-ins / SOS as SMS from the phone with signal, watch mobile service state, add the position | Platform component | app |
| Android Keystore (platform component) | per phone | Feature #5: holds each phone's plugin publisher key (ECDSA P-256), which never leaves the phone | Platform component | app |
| AndroidX CameraX (camera-core, camera-camera2, camera-lifecycle) | 1.7.0 | Feature #6: remote camera and synced capture (one photo per request, camera closed right after) | Apache-2.0 | app |
| AndroidX Lifecycle Process (`ProcessLifecycleOwner`) | 2.11.1 | Feature #6: lets the engine bind the camera to the app's foreground lifetime | Apache-2.0 | app |
| Android MediaStore, ExifInterface (platform APIs) | Android 10+ / 8+ | Document scanner: turns the photo upright (EXIF) and saves scans to Pictures/PhoneNix; activity export to Downloads/PhoneNix (no storage permission) | Platform API | app |
| Android PdfDocument (platform API) | Android 8+ | Document scanner step two: writes the searchable PDF (scanned page + invisible text layer) | Platform API | app |
| Android MediaPlayer + Storage Access Framework picker (platform APIs) | Android 8+ | Synced speakers: plays the shared track and lets the coordinator choose an audio file (no storage permission) | Platform API | app |
| Android SensorManager / AudioRecord (platform APIs) | Android 8+ | Feature #6: light, accelerometer and microphone level for the room snapshot (only the level is kept) | Platform API | app |
| pptxgenjs | 4.0.1 | Generates the submission deck (`tools/deck/build.js`); not part of the app | MIT | tools |
| Microsoft PowerPoint (desktop, via COM) | Microsoft 365 | Renders the deck to PNG for layout checks, embeds fonts and exports the PDF (`tools/deck/*.ps1`) | Proprietary (participant's licence) | tools |

