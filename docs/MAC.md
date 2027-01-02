# VoxNote for macOS

Runs on macOS 12 (Monterey) and newer, on Intel Macs and Macs with an Apple chip. Each chip has its own file.
It does what the Android app does, with the same code for recognition, My Vocabulary, speakers, History and export.

## Install

1. Open the `.dmg` and drag VoxNote to Applications.
2. The first time, right-click VoxNote, choose Open, and Open again. The app has no Apple developer signature, so a normal double-click is refused.
   On macOS 15 and newer: double-click, then System Settings › Privacy & Security › Open Anyway.
3. Allow the microphone. After an update macOS can ask again; if VoxNote then hears nothing, remove it from the list under
   System Preferences › Security & Privacy › Microphone and open it again.

Texts and settings are in `~/Library/Application Support/VoxNote`. My Vocabulary moves between phone and Mac with Export and Import.

## Different from the phone

| Phone | Mac |
| --- | --- |
| Vibrates when a name is said | Plays a sound, and the Dock icon jumps |
| Notification while listening | The window; it keeps listening behind other windows, and the screen stays on |
| Reads a reply aloud with the phone's voices | The same with the voices of macOS |
| Transcribes the sound of other apps | Not available. A virtual sound device (such as BlackHole) chosen as microphone does this |
| Dictation into other apps, quick settings tile | Not available |
| whisper.cpp and transcribe.cpp models | Not available: audio files use TinyASR too, without speaker names |
| OGG and OPUS files | Not available: macOS reads WAV, AIFF, MP3, M4A/AAC, FLAC, MP4 and MOV |

Keys: ⌘L start and stop, ⇧⌘H hold, ⌘N new conversation, ⇧⌘C copy all, ⌘= and ⌘- text size, ⌘1 to ⌘6 screens, Esc back.

## How it is built

`mac/` is a Gradle build of its own (Compose Multiplatform), so the Android build does not depend on it.

    ./gradlew -p mac test                     # the Android app's tests and the Mac's own, also on Linux
    ./gradlew -p mac packageDmg checkMinimum  # on a Mac, for the chip of that Mac; needs JDK 21, Rust and Xcode's command line tools

- `sharedCode` copies the Android app's Kotlin files and changes the texts that speak of a phone. The build stops when such a text is gone.
- `src/main/kotlin/platform` has the few Android calls those files make, done the Mac way. `src/main/kotlin/voxnote` replaces what is only for Android.
- `native/` has the microphone permission, the share menu and staying awake.
- ONNX Runtime stays at 1.19.2: the version in the Android app needs macOS 13.4. `checkMinimum` reads from every library which macOS it needs.
- Both apps use `sounds/yamnet.onnx`, Google's `yamnet.tflite` converted with tf2onnx 1.16.1 (`--opset 17`). On 27 test windows the top label was the same 26 times and no score differed by more than 0.17; most of that is rounding in the compressed model.
- Of the icon library only the icons in use are packed (`slimIcons`), and language packs are read where they are in the app, not unpacked.
- `.github/workflows/mac.yml` builds and tests on GitHub's Macs, one of each chip. They run macOS 15, as GitHub has no macOS 12 any more.

`VoxNote.app/Contents/MacOS/VoxNote --self-test speech.wav` plays a file into live transcription and prints the text. `--play speech.wav` opens the app with
that file (16 kHz mono WAV) in place of the microphone.
