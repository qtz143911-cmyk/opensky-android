# Opensky for Android (`opensky-android`)

Native Kotlin + Jetpack Compose Android port of [saadkamal/opensky](https://github.com/saadkamal/opensky) (the MIT-licensed open-source alternative to OpenAI Skydive).

## Desktop → Android Architecture Mapping

| Opensky Desktop (`saadkamal/opensky`) | Android Port (`opensky-android`) |
| --- | --- |
| `design/tokens.json` | `app/src/main/java/com/opensky/android/ui/theme/OpenskyTheme.kt` |
| `app/commands.js` (RUN-1 & RUN-2) | `core/ActionModels.kt`, `core/LocalCommands.kt` |
| `app/controls/guard.js` (Ask First & RUN-5) | `core/SafetyGuard.kt` |
| `app/ai.js` (Provider & key detection) | `ai/AiProviders.kt` |
| `app/chat-completions.js` | `ai/ChatClient.kt` (OkHttp + native `screen` tool calling) |
| `app/gemini-wire.js` | `ai/GeminiLiveClient.kt` (OkHttp WebSocket, `MEDIA_RESOLUTION_HIGH`, silent tool response) |
| `app/controls/{mac,windows,linux}.js` | `service/OpenskyAccessibilityService.kt` (gestures, global actions, UI tree, API 30+ `takeScreenshot()`) |
| `app/bar.js` + overlay canvas | `service/FloatingBarService.kt` (draggable bar, voice input, approval card, pointer/box/label/numbers overlay) |
| Encrypted key storage (`AI-4`) | `storage/PreferencesStore.kt` (`EncryptedSharedPreferences`) |

## Build & Run

Open `/home/antigravity/opensky-android` in Android Studio, or run from terminal:

```bash
gradle testDebugUnitTest assembleDebug
```

Requires Android SDK 35 (`local.properties` is preconfigured for `/opt/android-sdk`) and JDK 17+.

## Permissions Needed on Device
1. **Microphone** (`RECORD_AUDIO`) — for voice commands.
2. **Display over other apps** (`SYSTEM_ALERT_WINDOW`) — for the floating bar and annotation overlay.
3. **Accessibility Service** — for reading controls, `show numbers`, tapping, scrolling, typing, and screenshots.

## Works Offline / With No API Key
- `scroll down` / `scroll up` (plus Spanish, Arabic, Swahili, Chinese, and Hindi/Hinglish)
- `open settings` / `open chrome` / `open calculator` / `open files` / `open camera`
- `show numbers` → `click 2`
- `point to Search`
- `label Hello`
- `back` / `home` / `recents` / `notifications` / `screenshot`

## License
MIT (matching upstream `saadkamal/opensky`).
