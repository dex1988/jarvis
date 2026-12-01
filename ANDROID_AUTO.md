# Android Auto compatibility and research

**JARVIS is a native Android system assistant, not an Android Auto projection app.** The app provides Android's `VoiceInteractionService`/session integration and requests the user-approved assistant role. Android Auto has no general-purpose assistant projection category; the manifest intentionally has no car-app service, automotive category metadata, or `CAR_LAUNCHER` declaration.

## Official category and API fit

The current [Android for Cars supported-app categories](https://developer.android.com/training/cars) are purpose-specific:

- **Audio media** uses a `MediaBrowserService`/`MediaSession` (or approved templated-media architecture) to browse and play music, radio, audiobooks, and similar content. JARVIS generates conversational answers; it is not a media catalog or player.
- **Messaging notifications** use `MessagingStyle` conversations and reply/mark-read actions. JARVIS has no person-to-person conversations, so presenting assistant prompts as messages would be a category mismatch.
- **Navigation, point of interest, IoT, and weather** can use Android for Cars App Library templates when the app actually performs that category's function. JARVIS does not.
- **Calling** and **templated messaging** are restricted labs; templated media is an early-access program. These are not general-purpose assistant APIs.
- **Parked Android Auto apps** currently support games only. Other parked categories such as video are for Android Automotive OS, not Android Auto projection.

`CarAppService`, its templates, `HostValidator`, and the Android Auto category metadata are not a general-purpose projection mechanism. `HostValidator` validates a connecting host; it does not grant category eligibility. The platform exposes specific integration contracts for eligible categories—for example, media voice queries are delivered to media-session search/playback callbacks and navigation intents target navigation apps. There is no official Android Auto API for projecting an arbitrary AI chat/assistant UI with Talk and Stop controls.

Android Auto developer mode and **Unknown Sources** only affect testing/discovery for supported integration types. They cannot add an unsupported category. The official [Desktop Head Unit (DHU)](https://developer.android.com/training/cars/testing/dhu) is a host simulator for eligible Android Auto apps, not a way to make an ordinary launcher activity project.

## Hands-free phone alternative

Choose JARVIS as the default digital assistant from **Settings → System Assistant → Android** in the app, then approve Android's role prompt. The system can then route supported assistant gestures/buttons into JARVIS's voice-interaction session. Exact settings labels and which Samsung gestures/buttons are available vary by One UI/device configuration; a public API for binding JARVIS to a specific steering-wheel button is not available.

The phone app also has a large-touch-target **CAR MODE**. AndroidX `CarConnection` detects Android Auto projection and can optionally activate that phone UI. This does not project the JARVIS interface onto the car display. The phone app continues to use the same provider selection/fallback, OpenRouter and other provider integrations, personality, and Android Keystore-encrypted keys.

Optional **Hey JARVIS** listening uses Android's on-device `SpeechRecognizer` when Android 12+ has an on-device recognition service and model installed; it does not use a paid wake-word API. This is general speech recognition restarted between utterances, not a dedicated low-power hotword detector. It can use more battery, may not be available on every device, and is user-started with a visible foreground-service notification. JARVIS pauses recognition while it speaks to avoid hearing its own response. Android may stop or restrict microphone use in the background or with the screen off; this is not guaranteed to behave like a hardware hotword engine and it does not auto-start after reboot. Optional follow-up listening starts after TTS finishes.

## Microphone and audio routing

The app requests `RECORD_AUDIO` for in-app capture and for the explicitly enabled foreground wake-word service. Normal speech recognition uses Android `SpeechRecognizer` and may use a network service; wake-word mode specifically requests Android's on-device recognizer. Android documents that `SpeechRecognizer` is not intended for continuous recognition, which is why wake mode is optional and is not represented as a low-power always-on feature.

JARVIS uses Android assistant/navigation speech audio attributes and transient audio focus that permits music ducking; it releases focus when TTS completes so media can resume. Android and connected equipment still select the playback/capture routes. Diagnostics report AndroidX `CarConnection`, visible Bluetooth audio devices, and the communication route, but cannot prove that the head unit's microphone is active. Android Auto, Bluetooth HFP/LE Audio, Samsung firmware, and the vehicle choose routes; availability varies across devices and connections. JARVIS does not force a route or claim access to a vehicle microphone, steering-wheel input, or echo cancellation. Check **Diagnostics** and test speech/TTS while parked.

## Verification and remaining restrictions

- **Android Auto projection, car-microphone selection, and steering-wheel behavior are not implemented** because no supported general-assistant projection/control API exists.
- **Not physically verified:** assistant-role discovery/gesture routing on One UI, Android Auto connection callbacks, in-car Bluetooth/HFP routes, media duck-and-restore behavior, on-device recognition availability, screen-off wake listening, and follow-up timing require testing on the Galaxy S24 FE and a connected vehicle.
- The default assistant role and foreground microphone path use public Android APIs; system/firmware policy can still limit invocation and screen-off operation.
- **DHU was not run** in this environment: no device is connected, and JARVIS is not eligible for an Android Auto projection category. DHU would not validate assistant-role gestures or phone audio routing.
- Developer mode, sideloading, third-party installers, and DHU do not grant eligibility or head-unit microphone access. JARVIS does not rely on KingInstaller or AAAD as compatibility mechanisms.

Official references: [Android for Cars supported categories](https://developer.android.com/training/cars), [Android Auto platform and manifest declarations](https://developer.android.com/training/cars/platforms/android-auto), [Android for Cars App Library](https://developer.android.com/training/cars/apps), [Android assistant role](https://developer.android.com/reference/android/app/role/RoleManager#ROLE_ASSISTANT), [VoiceInteractionService](https://developer.android.com/reference/android/service/voice/VoiceInteractionService), [CarConnection](https://developer.android.com/reference/androidx/car/app/connection/CarConnection), [SpeechRecognizer](https://developer.android.com/reference/android/speech/SpeechRecognizer), and [DHU testing](https://developer.android.com/training/cars/testing/dhu).
