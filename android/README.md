# Recipes for Android

Native Android port of the recipe library. Everything is built inside Docker;
nothing (JDK, Android SDK, Gradle) is installed on the host.

## Build

From the repository root:

```sh
android/build.sh assembleDebug testDebugUnitTest
```

or from this directory:

```sh
./build.sh assembleDebug testDebugUnitTest
```

`build.sh` works from any current directory and mounts the checkout the script
lives in, so separate checkouts / git worktrees can build concurrently.

On the first run it builds the image `recipe-android-build` from
`docker/Dockerfile` (JDK 21, Android command-line tools, platform 37.2 and
build-tools 37.0.0) and accepts the SDK licences. Later runs reuse the image;
it is rebuilt automatically when the Dockerfile changes. Gradle's home is the
named volume `kr-android-gradle`, so dependencies survive container runs.

The build user takes the host uid/gid, so files in the checkout stay owned by
you.

## Install

The debug APK lands at:

```
android/app/build/outputs/apk/debug/app-debug.apk
```

Install it on a connected device or emulator:

```sh
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.reciperepository.app/.MainActivity
```

Or open the APK on the device.

For daily use, install the release build instead: a debuggable build runs
Compose much slower, so screen changes and scrolling stutter. It is signed with
the same debug key, so it installs over the debug app and keeps its data:

```sh
android/build.sh assembleRelease
adb install -r android/app/build/outputs/apk/release/app-release.apk
```

## Notes

- `minSdk` is 29, `compileSdk` is 37.2 and `targetSdk` is 37 (the newest API
  supported by stable AGP 9.5). ABIs are limited to `arm64-v8a` and `x86_64`.
- The sherpa-onnx AAR is not on Maven. The `downloadSherpaOnnx` Gradle task
  fetches `sherpa-onnx-2.0.3.aar` from its GitHub release into `app/libs/`
  before the build (gitignored). To refresh it, delete the AAR and rebuild.
- `packaging.jniLibs.useLegacyPackaging = true` is required by
  youtubedl-android, which extracts its Python/ffmpeg payload at runtime.
- `Gradle 9.9.3` is pinned by the wrapper; Kotlin 2.5.0, AGP 9.5.3, KSP 2.3.15,
  Compose BOM 2026.12.00 and Material 3 1.5.0 (Expressive).
