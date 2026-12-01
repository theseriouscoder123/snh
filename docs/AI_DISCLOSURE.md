# Third-party technology & AI disclosure

Required by the SNH'26 rules (§7): disclose significant third-party technologies, APIs, models, datasets and services.
Add a row **the moment** something is introduced.

## AI-assisted development
| Tool | How it was used |
|---|---|
| Claude Code (Anthropic) | Code generation, test writing, debugging help, documentation drafts. All code reviewed and understood by the participant. |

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
