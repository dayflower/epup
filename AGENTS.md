# Working on epup

epup is a Kotlin Android app that prepares images for Hipoink Einky e-paper keychains and sends them over NFC.

## Build and run

Open the repository root in Android Studio with support for Android Gradle Plugin 9.2, or use the Gradle wrapper from the command line. Use JDK 17 or later and install Android SDK Platform 37 and SDK Build Tools 36.0.0. For command-line builds, set `ANDROID_HOME` to the SDK directory if Gradle cannot locate it. The project uses AGP 9.2.1 and Gradle 9.4.1, targets API 36, and supports Android 9 (API 28) and later. [AGP 9.2 compatibility](https://developer.android.com/build/releases/agp-9-2-0-release-notes#compatibility)

```sh
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`. To build and install it on a connected phone with USB debugging enabled, run `./gradlew :app:installDebug`.

## Code map

| Source | Responsibility |
| --- | --- |
| [MainActivity.kt](app/src/main/java/com/github/dayflower/epup/MainActivity.kt) | Screen state, NFC reader mode, and the identify, edit, save, and transfer flows. |
| [Keychain.kt](app/src/main/java/com/github/dayflower/epup/Keychain.kt) | Configuration parsing, profile identification, compression capability, and device palette selection. |
| [Images.kt](app/src/main/java/com/github/dayflower/epup/Images.kt) and [Gallery.kt](app/src/main/java/com/github/dayflower/epup/Gallery.kt) | Crop, resize, dither, and store prepared images and their color metadata in profile-specific galleries. |
| [Payload.kt](app/src/main/java/com/github/dayflower/epup/Payload.kt) | Convert logical inks to device pixel codes, apply panel orientation, and package LZO1X blocks into `D3` fragments. |
| [Transfer.kt](app/src/main/java/com/github/dayflower/epup/Transfer.kt) and [AndroidNfc.kt](app/src/main/java/com/github/dayflower/epup/AndroidNfc.kt) | Recheck the destination, transfer the image, poll for refresh completion, and manage the ISO-DEP connection. |

The [JVM tests](app/src/test/java/com/github/dayflower/epup) cover image preparation, gallery behavior, configuration parsing, byte packing, and transfer state handling.

See [DEVELOP.md](notes/DEVELOP.md) for supported e-paper panels, NFC transfer behavior, and hardware verification.
