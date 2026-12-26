# MS Camera

A minimal native Android camera app written in Kotlin. It takes plain photos and records plain videos straight to the phone's gallery — no filters, no beauty mode, no extra apps.

It uses **CameraX** and **AndroidX only** — no Google Play services, no Google Play dependencies, and no internet permission. It is built to work on Huawei phones (EMUI / HarmonyOS), realme phones and any other Android phone without Google apps.

## Why this app exists

MS Camera was made for a doctor working in an aesthetic clinic who uses an Android phone and needs photos with **no effects** — no beauty filter, no skin smoothing, no automatic "enhancement". Stock camera apps often apply beautification or scene processing without telling you, which hides the very skin details a clinician needs to see. This app was built from scratch for that purpose: what you see in the preview is what the camera sensor captured, and that is exactly what gets saved — plain, true-to-life photos straight into the phone's normal Gallery.

## What it does

- Full 4:3 live camera preview showing the complete frame (never cropped in from the sides). In portrait the preview sits between the top buttons and the bottom controls, so zoom buttons and mode switches never cover the picture.
- **Photo mode**: take a photo with the shutter button and the standard system shutter sound; toggle **flash** on / off.
- **Video mode**: record video with sound — tap once to start, tap again to stop, with the standard start/stop sounds. A timer counts up while recording, and the shutter shows a red dot when idle and a red square while recording. The flash button becomes a continuous **torch** that can be switched on or off even during recording.
- **Zoom presets**: buttons such as `1x`, `2x`, `5x`, `10x` (plus a zoom-out preset like `0.5x` if the current camera zooms below 1x) built from the zoom range the camera reports. They work in photo and video mode and are disabled while recording. A single fixed-focus camera with no zoom simply shows no zoom row.
- **Video settings** (gear button, shown in video mode only): opens its own **Video settings screen** on top of the camera — Back returns to the camera.
  - **Resolution**: the video qualities the current camera supports, shown as 4K · 2160p / 1080p · Full HD / 720p · HD / 480p · SD.
  - **Frame rate**: 24 / 30 / 60 fps — only the rates the camera reports are listed (the realme Note 50 back camera reports 24 and 30 fps, so 60 fps is not offered there).
  - The choice is saved as soon as you tap it and is applied when you return to the camera (the video pipeline is rebuilt). If the active lens cannot do the chosen resolution, CameraX falls back to the closest lower supported quality (e.g. 4K requested on the front camera → highest quality it supports).
- Switch between **back and front** camera.
- **Gallery** button shows the newest saved photo or video as a round thumbnail and opens it in the phone's gallery app (shows the gallery icon before anything is saved, and opens the gallery app itself if there is nothing yet).
- Photos and videos are saved automatically to the phone's gallery in `DCIM/Camera` (`IMG_….jpg` / `VID_….mp4`) — the same camera roll folder the stock camera uses — so they appear in the main Gallery view right away.

## No filters, no beauty mode, no effects

- The app never applies a filter, beauty effect, skin smoothing, HDR effect, sticker, overlay, or bitmap post-processing.
- It never opens or hands off to a manufacturer camera app (Huawei, realme, Samsung, etc.), so none of their beauty modes, scene enhancements, or colour effects are involved. It talks directly to the camera through Android's standard Camera2 API (via CameraX).
- Photos are written straight from CameraX's `ImageCapture` pipeline as JPEG at quality `100`, including the normal camera rotation metadata.
- Videos are written straight from CameraX's `VideoCapture` + `Recorder` pipeline (camera frames + microphone audio, H.264/AVC in MP4). The app never re-encodes or post-processes them.
- The UI controls are ordinary Android views drawn around the preview; they are never part of the saved photo or video.

## Install on a Huawei phone (or any Android phone)

1. Build or use the ready release APK at `dist/MSCamera-1.1.0-release.apk` (the debug test build is `dist/SimpleCamera-debug.apk`).
2. Copy the APK to the phone (USB, Bluetooth, cloud drive, etc., or send it to whoever you are sharing it with).
3. Open it on the phone and allow **Install unknown apps** for the file manager/browser you used.
4. Open **MS Camera** and tap **Allow** when asked for camera access.
5. Optional: when you switch to **VIDEO** mode the first time, Android asks for microphone access. Allow it to record sound; if you decline, videos are recorded silently.
6. Take a photo or record a video — it appears immediately in the phone's **Gallery** main view, in the **Camera** album (`DCIM/Camera`).

With USB debugging enabled, you can also install from a computer:

```bash
adb install -r dist/MSCamera-1.1.0-release.apk
```

The release APK is signed with the project's own release key (kept in `keystore/`, with its passwords in `keystore.properties`) and minified with R8. It can be shared and sideloaded directly. Keep the keystore and `keystore.properties` private and backed up: future updates must be signed with the same key. If the debug build is already installed on a phone, uninstall it first — Android rejects a release-signed update over a debug-signed install (signature mismatch). Photos and videos already saved in `DCIM/Camera` are not affected.

## Open and build in Android Studio

1. Open this folder (`SimpleCamera`) in Android Studio.
2. Let Gradle sync (JDK 17, Android SDK 35).
3. Connect your phone with USB debugging on and press **Run**.

Or from the command line:

```bash
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

Release build (signed automatically from `keystore.properties` when present):

```bash
./gradlew :app:assembleRelease
```

The release APK is written to `app/build/outputs/apk/release/app-release.apk`. Without `keystore.properties` the release build is unsigned.

## Permissions

| Permission | When it is needed | Why |
| --- | --- | --- |
| `CAMERA` | Always | Show the preview, take photos, record video |
| `RECORD_AUDIO` | Asked only when you first switch to VIDEO mode (optional) | Record sound in videos. If denied or unavailable, videos are recorded without audio; photos and silent video still work |
| `WRITE_EXTERNAL_STORAGE` / `READ_EXTERNAL_STORAGE` | Android 9 (API 28) and older only | Save photos/videos to public `DCIM/Camera` and add them to the gallery |
| Any Google / internet permission | Never requested | Not present in the manifest |

On Android 10+ photos and videos are saved through `MediaStore`, so no storage permission is needed. The app also declares that a microphone is optional, so it can be installed on devices without one.

The realme Note 50 (Android 15) reports its zoom range as 1x–10x (no sub-1x/ultra-wide zoom) and its video frame-rate ranges as 24 and 30 fps (no 60 fps mode); the zoom buttons and the frame-rate list follow what each camera reports.

## Technical notes

- Language: Kotlin
- Camera library: AndroidX CameraX `1.4.2` (`camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-view`, `camera-video`)
- UI: plain Android views (`PreviewView`, `ImageButton`, `LinearLayout`, `RadioGroup`) with AppCompat; no Compose/Material dependency needed
- Screens: `MainActivity` (camera) and `VideoSettingsActivity` (video resolution / frame-rate settings, pushed on the activity stack — not a popup or dialog)
- Zoom: follows the camera's `ZoomState` (min/max zoom ratio) and calls `CameraControl.setZoomRatio`
- Video: `Recorder` with a quality selector built from the saved resolution setting, `VideoCapture.Builder.setTargetFrameRate` built from the saved frame-rate setting and the camera's reported AE frame-rate ranges, and `Recorder.getVideoCapabilities(...).getSupportedQualities(SDR)` for the settings list. The actual frame rate is still decided by the camera/encoder for the chosen resolution.
- Microphone: runtime `RECORD_AUDIO` request on first entry to video mode; video falls back to silent if denied or unavailable
- Minimum Android version: 7.0 (API 24) — covers Huawei phones on EMUI 5+ and HarmonyOS
- Target / compile SDK: 35; version 1.1.0 (versionCode 2)
- Package name: `com.simplecamera.app`
- Lifecycle: camera use cases are bound to the Activity lifecycle, so the camera is released automatically when you leave the app. Stopping while recording finishes and saves the current clip.
- Rotation: the capture/recording rotation is updated when the phone rotates; the selected lens, flash/torch state and photo/video mode are preserved. (In landscape the preview fills the screen behind the controls.)
- Battery / resources: no background services, no internet, no ads, no analytics

### If the flash button is dimmed

The button is disabled when the current lens has no flash unit (many front cameras do not) or when the current device has no flash. Switch back to the rear camera to use the flash. In video mode the flash button controls a continuous torch instead of a still-photo flash.

### If the gallery button says "No gallery app found"

The app tries three routes: viewing the newest saved photo or video, opening the system gallery app, then opening the image collection. If a phone has a non-standard ROM with no gallery handler at all, install or enable any gallery app. On Huawei EMUI / HarmonyOS, the built-in Gallery app handles all three.

## Project structure

```text
SimpleCamera/
├── app/
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/simplecamera/app/
│       │   ├── MainActivity.kt           # camera preview, photo capture, zoom, video recording, gallery
│       │   └── VideoSettingsActivity.kt  # video resolution / frame-rate settings screen
│       └── res/
│           ├── color/radio_button_tint.xml
│           ├── layout/activity_main.xml
│           ├── layout/activity_video_settings.xml
│           ├── layout/view_zoom_chip.xml
│           ├── layout/view_settings_option.xml
│           ├── drawable/           # icons, scrims, pill and shutter buttons
│           ├── mipmap-*/           # launcher icons
│           ├── xml/                # backup exclusion rules
│           └── values/             # strings, colors, theme
├── dist/
│   ├── MSCamera-1.1.0-release.apk    # signed, minified release build to share
│   └── SimpleCamera-debug.apk        # debug test build
├── keystore/mscamera-release.jks    # release signing key (keep private; ignored by git)
├── keystore.properties              # signing passwords (keep private; ignored by git)
├── gradle/libs.versions.toml
├── build.gradle.kts
├── settings.gradle.kts
└── README.md
```
