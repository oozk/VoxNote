# Building the Android app

For the Mac version, see [MAC.md](MAC.md).

## Requirements
* JDK 17 or newer (tested with 21)
* Android SDK Platform 35, Build-Tools 35.0.0, NDK **27.2.12479018**, CMake **3.22.1**
  (Android Studio installs these automatically from the Gradle files; on the command line:
  `sdkmanager "platforms;android-35" "build-tools;35.0.0" "ndk;27.2.12479018" "cmake;3.22.1"`)
* **Rust** from <https://rustup.rs> for TinyASR, with the Android targets:
  `rustup target add aarch64-linux-android x86_64-linux-android`

The first build downloads the bundled TinyASR language packs (about 140 MB) from GitHub, checks their SHA-256 and keeps
them in `~/.gradle/caches/voxnote-tinyasr`. Choose the packs with `voxnote.packs` in `gradle.properties`.

The TinyASR, whisper.cpp and transcribe.cpp sources are vendored (`engine-tinyasr/src/main/rust`, `app/src/main/cpp/third_party`,
`engine-transcribe/src/main/cpp/third_party`), so apart from two
small Rust crates and the packs the native build needs no network access. Gradle downloads the Java libraries, ONNX Runtime included. The project has three Gradle modules: `app`,
`engine-tinyasr` and `engine-transcribe`.
A clean build compiles ggml twice per ABI and takes a few minutes.

## Android Studio
Open the project folder, wait for the Gradle sync, then run the `app` configuration on a device.

## Command line
```bash
echo "sdk.dir=/path/to/Android/sdk" > local.properties
```
```bash
./gradlew :app:assembleDebug
```
Output: `app/build/outputs/apk/debug/app-debug.apk`

### Signed release APK
Create a keystore once:
```bash
keytool -genkeypair -keystore release.keystore -alias offline-transcriber -keyalg RSA -keysize 3072 -validity 10000
```
Then create `keystore.properties` in the project root (it is git-ignored):
```
storeFile=release.keystore
storePassword=...
keyAlias=offline-transcriber
keyPassword=...
```
```bash
./gradlew :app:assembleRelease
```
Output: `app/build/outputs/apk/release/app-release.apk`. Without `keystore.properties`, the
release build is signed with the debug key. R8 leaves out code and resources that nothing uses
(`app/proguard-rules.pro` keeps the app's own classes), and the build is not debuggable. Give people this one. An update only installs over an app signed with the same key.

### Install
```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

## Notes
* ABIs: `arm64-v8a` (phones and tablets). For an emulator or Chromebook: `-Pvoxnote.abis=x86_64`. The arm64 build
  targets ARMv8.2-A with fp16 and dot-product (practically every arm64 phone since 2018).
* Native code is always compiled with optimisations, even in debug builds, because an
  unoptimised whisper.cpp is 10–50× slower.
* Native libraries are linked for 16 KB page sizes (needed for Android 15+ devices).
