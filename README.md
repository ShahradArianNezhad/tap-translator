# German Translator Overlay (Android MVP)

A single-module Kotlin Android app that displays a draggable **DE→EN** bubble over Instagram and other apps. Tapping it opens a full-screen selection overlay: drag over the area you want translated and release. The app captures the screen with Android's user-approved MediaProjection API, crops it to the selected region in memory, recognizes the German text with on-device ML Kit OCR, translates it to English with on-device ML Kit Translation, and displays both texts in a dismissible overlay card.

## Build

Open this repository in Android Studio and allow Gradle sync, then run the `app` configuration on an Android 10–14 device or emulator. The project uses **minSdk 24**, **compileSdk 35**, **targetSdk 34**, and Java 17. From a machine with Java 17 and the Android SDK installed, build with the included wrapper:

```sh
./gradlew :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Test the MVP

1. Install and launch the APK.
2. Tap **Start Translator**. Allow **Display over other apps** in Android Settings, then return to the app.
3. Allow notifications on Android 13+ (if declined, Android still keeps the foreground-service entry in system task controls).
4. Approve Android's screen-capture consent dialog. This is required before the overlay service starts; Android only lets an Activity show this consent dialog.
5. Open Instagram (or another app) and navigate to a German post or screen.
6. Tap the floating blue **DE→EN** bubble, then drag a box over the text or region you want translated. Release to capture that area; tap **Cancel** (or press Back) to leave selection mode without translating. The card shows the recognized German and its English translation. Tap **✕** to dismiss it; the bubble remains available. Drag the bubble to move it.
7. Use **Stop** in the persistent notification or **Stop Translator** in the app to remove the bubble and end the capture session.

If Instagram is unavailable in a test environment, use another app displaying German text. Secure/DRM-protected content may be blank in Android screen captures.

## Privacy and Android behavior

- No Accessibility Service, backend, screenshot file, or app-specific Instagram integration is used. Screen content stays in memory and is processed on-device.
- Text recognition uses ML Kit's **bundled Latin-script recognizer**, which handles German characters; ML Kit does not provide a separate `GermanTextRecognizerOptions` class. The bundled recognizer keeps OCR available offline.
- The German→English translation is on-device. Its ML Kit language model may need an internet connection for its first download; the overlay shows an indeterminate progress indicator and a download status while this happens. ML Kit does not expose a byte-level download progress callback.
- Android requires user consent from an Activity for each new MediaProjection session. The app asks during **Start Translator** (before showing the bubble), passes the result to the service, and retains one VirtualDisplay for subsequent taps (reusing that display is required on Android 14, which limits a consent session to one VirtualDisplay). While idle, the VirtualDisplay's output surface is detached (`setSurface(null)`), its `ImageReader` graphics buffers and background capture thread are released, and ML Kit's OCR/translation clients are lazily loaded and unloaded after inactivity—so no background frames are rendered or delivered until you select a region. If Android kills the service and it restarts without the one-use consent token, it recreates the bubble but asks the user to reopen the app and grant screen capture again.
- The ongoing notification explains that the foreground service keeps the bubble available and provides a stop action. The service intentionally remains active while the user switches apps.

## Project layout

- `MainActivity.kt` — overlay/notification permission flow and Activity-hosted MediaProjection consent.
- `OverlayService.kt` — foreground service, capture-session owner, and OCR/translation orchestration.
- `ScreenshotHelper.kt` — one reusable VirtualDisplay with an on-demand ImageReader surface (detached while idle) and rotation resizing.
- `TranslatorHelper.kt` — lazy-loaded ML Kit OCR and German→English translation with idle resource release.
- `OverlayManager.kt` — draggable bubble, loading state, result and retry cards.
- `RegionSelectionOverlay.kt` — full-screen drag-to-select overlay with a cancel action.
- `ScreenRegion.kt` — selected screen bounds and capture coordinate validation.
- `app/src/main/AndroidManifest.xml` — overlay, notification, and mediaProjection foreground-service declarations.
