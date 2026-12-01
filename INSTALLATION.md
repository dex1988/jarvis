# Install JARVIS for Android

## Choose an AI provider

JARVIS supports [Google Gemini](https://aistudio.google.com/apikey), [Groq](https://console.groq.com/keys), [OpenRouter](https://openrouter.ai/settings/keys), [Mistral AI](https://console.mistral.ai/api-keys), and custom OpenAI-compatible HTTPS endpoints. Create a key with your chosen provider and keep it private. Provider pricing, quotas and data-use terms differ; review them before sending private information.

## Download the APK

Choose the standard [JARVIS.apk](JARVIS.apk) or the explicitly labeled [JARVIS-debug.apk](JARVIS-debug.apk) from the repository. The debug build is intended for testing and uses a nonpersistent debug signing key; installing a future debug build may require uninstalling the previous one first.

The latest debug build is also available as a GitHub Actions artifact:

1. Open the repository on GitHub and select **Actions**.
2. Choose **Build JARVIS Android APK** and open the latest successful run on `main` (or start it with **Run workflow**).
3. Under **Artifacts**, download **JARVIS-Android-Debug-APK**. The download is a ZIP file.
4. On the phone, extract the ZIP using My Files. It contains `JARVIS-debug.apk`.

Tap the APK to install it. If prompted, allow My Files or the browser to install unknown apps, then confirm **Install**. No Android Studio installation is required on the phone.

## First use on Samsung Galaxy S24 / Android 16

1. Open JARVIS and allow microphone access when you first use voice input. Allow notifications if you want the active-session notification.
2. Open **Settings → AI Providers**, add the key for each provider you want, then discover its models. Each key is encrypted separately using Android Keystore-backed AES-GCM.
3. Enable providers and move them to set failover priority. Groq is recommended first and Gemini 3.8 Flash second. Each provider has an individual connection test and diagnostic status.
4. Free Only is enabled by default for the added providers. It accepts only catalog entries with verified zero input/output pricing or a `:free` model identifier; missing price metadata is treated as paid. Groq currently prices `openai/gpt-oss-120b`, so disable Free Only for Groq to select it. Provider availability, prices and quotas can change.
5. Tap the circular **Talk** button, speak, and wait for the response. Text entry is available as a fallback. Speech input remains Android `SpeechRecognizer`; replies stream from the selected provider and are read by Android TextToSpeech.
6. In Settings, choose an installed English or Norwegian system voice, language, speaking speed, pitch, and personality. Gemini Live voice names are not available in this version.

## Wireless Android Auto and audio checks

JARVIS is a phone app with a phone-based car mode; it is not currently an Android Auto projection app. With the phone connected wirelessly, test voice input in the phone app while parked, then check whether the system-selected speech recognition microphone and TTS output use the car route. Android may route capture through the phone instead of the head unit. Check **Diagnostics** and the phone's Bluetooth/audio settings. No car microphone, echo cancellation, steering-wheel button, or music ducking behavior is promised by this release.

## Android Auto developer testing and third-party installers

Android Auto developer mode can be enabled by opening Android Auto settings, tapping its version field repeatedly, confirming developer mode, then using the developer menu. This enables development/testing features; it does not make an unsupported app category valid. The Android Auto Desktop Head Unit (DHU) is an official host simulation for apps that implement an eligible car-app category.

KingInstaller and AAAD are third-party tools and are not official Android Auto compatibility mechanisms. JARVIS does not declare a false media, messaging, navigation, or other category to appear in the car launcher. These installers cannot grant privileged microphone access or guarantee projection, and using them may violate service terms or expose the device to risk. See [ANDROID_AUTO.md](ANDROID_AUTO.md).

## Updating

Download and install the new APK over the existing app. GitHub Actions debug APKs use a debug signing certificate. A debug APK signed by a different machine/CI certificate cannot update an installation signed by the previous certificate; uninstalling first removes local app data. For stable releases, configure a persistent release signing key in GitHub Secrets and build every release with that same certificate. Never commit signing keys. Details: [README.md](README.md).

## Troubleshooting

- **Invalid key/model list:** Re-enter the key for that provider and use its **Discover Models** or **Test** action.
- **Quota (HTTP 429):** Check the selected provider's usage and quota. JARVIS tries the next enabled provider when automatic failover is on; it does not activate billing.
- **No speech recognition:** Check microphone permission, network, and whether an Android speech recognition service is installed/enabled. Type a message to test the selected provider separately.
- **No spoken answer:** Check the selected TextToSpeech engine, installed language voice data, media volume, and Bluetooth route.
- **Android Auto uses the wrong microphone/output:** Android controls wireless projection routing. Disconnect/reconnect Bluetooth and Android Auto, verify the active route in system settings, and retry while parked. JARVIS cannot force access to a head-unit microphone.
- **Samsung background restrictions:** Keep JARVIS unrestricted in **Settings → Apps → JARVIS → Battery** if you need an active session to continue while switching apps. Do not disable Android microphone privacy controls.
