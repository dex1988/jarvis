# Changelog

## 0.2.0 — Native Android assistant

- Added the Android assistant role, VoiceInteractionService/session entry point, optional on-device wake phrase listening, and configurable follow-up listening.
- Added Android Auto connection diagnostics, Bluetooth audio-route reporting, optional automatic phone Car Mode, and speech audio focus with duck/restore behavior.
- Android Auto screen projection, head-unit microphone selection, steering-wheel controls, and screen-off wake reliability remain system/device dependent and require physical testing.

## 0.1.0 — Initial Android build

- Added standalone Kotlin/Compose assistant for Android with encrypted API-key storage, Gemini model discovery/text requests, personality customization, Android speech recognition, and TextToSpeech.
- Added settings, diagnostics, optional local history, car mode, notification voice-session controls, and a Quick Settings launch tile.
- Documented that Android Auto projection, Gemini Live, default-assistant role, car audio routing, and physical-device integration are not implemented/verified.
- Added Android unit tests and a GitHub Actions workflow for test, lint, debug APK build, and APK artifact upload.
