# Android Auto compatibility and research

**Status: no Android Auto projection integration is declared in this build.** The app remains usable as a standalone phone app, including its large-touch-target car mode.

## Platform distinction and supported categories

Android Auto is a phone-projection host: the phone app provides a supported service/interface and Android Auto renders a driver-optimized experience. Android Automotive OS is a separate Android system installed in a vehicle. They are not interchangeable.

The official [Android for Cars supported-app categories](https://developer.android.com/training/cars) include audio media, communication/messaging notifications, navigation, point of interest, and restricted templated categories. The eligible categories vary by Android Auto versus Android Automotive OS and by distribution track. Android Auto parked experiences are currently limited to games. A general-purpose AI voice assistant is not an eligible category by itself. `CarAppService` and the Android for Cars App Library provide templates only for eligible categories; `HostValidator` validates a host, not an app's eligibility. JARVIS does not falsely advertise itself as navigation, media, messaging, or calling.

Eligible apps declare category metadata such as `com.google.android.gms.car.application` and the corresponding automotive app descriptor. Since JARVIS has no eligible category, its manifest intentionally contains no car-app service, category metadata, or car launcher entry. This avoids an experimental host integration interfering with the supported phone app.

## Discovery, developer mode, DHU and installer claims

- Android Auto discovers apps that declare an eligible category and meet Android Auto's publishing/quality requirements. A regular launcher activity alone does not provide a driver-optimized projection app.
- Android Auto developer mode and Desktop Head Unit are official tools to test an eligible implementation. They do not add a new app category.
- [KingInstaller](https://github.com/fcaronte/KingInstaller) describes installing packages with Play Store-like provenance to work around app-visibility restrictions, with optional Shizuku/root paths. This can affect whether a package appears to the host but does not make a generic assistant category supported, provide privileged assistant APIs, or grant head-unit microphone access. Its own README calls out limits for split APK visibility. [AAAD](https://github.com/shmykelsa/AAAD) distributes selected third-party apps and notes Android 14+ compatibility uncertainty in its project README. Neither tool is an official Android Auto compatibility mechanism. Compatibility with current Android Auto, Android 16, Samsung firmware, and a particular car is not guaranteed; this project does not depend on either installer.
- Wireless Android Auto transports audio and projection under system control. A phone app cannot assume access to the head-unit microphone or force car speaker routing. Samsung, Bluetooth, Android Auto, and the vehicle can each affect the selected route.

## Future work

If JARVIS later implements a genuinely eligible product category, it can add a separate `CarAppService`, `HostValidator`, category descriptor, and template UI behind a dedicated module/manifest configuration. Tests should include the DHU and a real eligible host. Until then, car mode on the phone is the supported in-car interface. Steering-wheel button interception, default assistant replacement, wake phrase monitoring, background microphone use, and controls for vehicle functions are not implemented.

References: [Android for Cars](https://developer.android.com/training/cars), [Android Auto platform](https://developer.android.com/training/cars/platforms/android-auto), [Android for Cars App Library](https://developer.android.com/training/cars/apps), and [Android Auto parked apps](https://developer.android.com/training/cars/parked/auto).
