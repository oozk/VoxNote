# VoxNote for macOS

There are three files. Apple menu › About This Mac shows the macOS version and the chip.

| Your Mac | File |
| --- | --- |
| macOS 27, which only Macs with an Apple chip (M1 or later) have | `macOS-27-AppleChip` |
| macOS 12 (Monterey) to 26 with an Apple chip | `macOS-12-Monterey-AppleChip` |
| macOS 12 (Monterey) to 26 with an Intel chip | `macOS-12-Monterey-Intel` |

Once installed, Settings › About VoxNote shows which one it is. Both versions have the same functions. The one for macOS 27 has a newer ONNX Runtime, the one of the Android app. The Monterey file for Apple chips also runs on macOS 27.
It does what the Android app does, with the same code for recognition, My Vocabulary, speakers, History and export.

## Install

1. Open the `.dmg` and drag VoxNote to Applications.
2. The first time, right-click VoxNote, choose Open, and Open again. The app has no Apple developer signature, so a normal double-click is refused.
   On macOS 15 and newer: double-click, then System Settings › Privacy & Security › Open Anyway.
3. Allow the microphone. After an update macOS can ask again; if VoxNote then hears nothing, remove it from the list under
   System Preferences › Security & Privacy › Microphone (macOS 13 and newer: System Settings › Privacy & Security › Microphone) and open it again.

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
- `-Pnewest` makes the version for macOS 27. Without it ONNX Runtime is 1.19.2: the version in the Android app needs macOS 13.4. `checkMinimum` reads from every library which macOS it needs.
- Both apps use `sounds/yamnet.onnx`, Google's `yamnet.tflite` converted with tf2onnx 1.16.1 (`--opset 17`). On 27 test windows the top label was the same 26 times and no score differed by more than 0.17; most of that is rounding in the compressed model.
- Of the icon library only the icons in use are packed (`slimIcons`), and language packs are read where they are in the app, not unpacked.
- `icon/VoxNote.iconset` becomes the icon file with Apple's `iconutil`. macOS 26 and newer use `icon/VoxNote.icon` instead, without it they put the small sizes on a grey tile. After a change to it, make `icon/Assets.car` again on macOS 26 with Xcode 26 (`actool` crashes on macOS 15):
  `xcrun actool mac/icon/VoxNote.icon --compile mac/icon --app-icon VoxNote --platform macosx --target-device mac --minimum-deployment-target 12.0 --enable-on-demand-resources NO --output-partial-info-plist /tmp/icon.plist` `icon/render.swift` shows an app's icon as Finder draws it at each size.
- `.github/workflows/mac.yml` builds and tests on GitHub's Macs, the Monterey version on macOS 15 with each chip (GitHub has no macOS 12 any more), and the newest version on macOS 27. The Monterey version is tried on macOS 27 too.

`VoxNote.app/Contents/MacOS/VoxNote --self-test speech.wav` plays a file into live transcription and prints the text. `--play speech.wav` opens the app with
that file (16 kHz mono WAV) in place of the microphone.
