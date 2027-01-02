# VoxNote: live, offline speech to text for Android and Mac

An Android app (Kotlin + Jetpack Compose + Rust/C++), with a Mac version made from the same code, that shows what people say **as they say it**,
like Google's Live Transcribe, but **entirely on the device**. It is based on
[TinyASR](https://github.com/dkaraush/tinyasr), the small streaming speech recogniser released by Telegram.

* **Live, not recorded.** Open the app and words appear while people speak. Microphone audio is never
  written to storage; only the text is saved (and that can be turned off).
* **No internet permission.** On Android, the app does not request `android.permission.INTERNET`, so Android
  itself blocks every network socket from the app. No analytics, ads, accounts or cloud backup.
* **Use it anywhere on the phone.** VoxNote is a system speech service, a voice-input popup for keyboards and
  websites, and a voice keyboard, so you can dictate into other apps with your own vocabulary.
* **My Vocabulary.** A large ADD KEYWORD button, alternative spellings, categories, paste-many,
  TXT/CSV import and export, plus exact word replacements. Built for thousands of terms.

## Install

### Android

1. On the phone, [download VoxNote 2.4.1](https://github.com/oozk/VoxNote/releases/download/v2.4.1/VoxNote-2.4.1.apk) (214 MB, so use Wi-Fi). No account is needed.
2. Open the file. If Android blocks it, tap **Settings**, allow your browser to install apps, and go back.
3. Tap **Install**. If Google Play Protect warns about an unknown app, choose **More details**, then **Install anyway**. It warns because
   VoxNote is not in the Play Store.
4. Open VoxNote and allow the microphone.

Needs Android 8 or later and a 64-bit ARM processor. Installing a newer version over the old one keeps your words and texts.
All versions are on the [Releases page](https://github.com/oozk/VoxNote/releases).

### Mac

For macOS 12 (Monterey) and later. The Mac files of 2.4.1 are not released yet; they will be added to the
[Releases page](https://github.com/oozk/VoxNote/releases). [docs/MAC.md](docs/MAC.md) explains how to install and build it.

**Tested so far:** automated tests, an Android emulator and GitHub's Macs. Version 2.4.1 has not been tried on a real phone or on Monterey itself yet.
Measured accuracy and its limits are in [docs/TESTING.md](docs/TESTING.md).

## Features

This is the Android app. [docs/MAC.md](docs/MAC.md) lists what is different on a Mac.

| Area | What's included |
|---|---|
| Live | **TinyASR**: streaming text with punctuation, large adjustable type, automatic switching between your languages, My Vocabulary while speaking, works with the screen off, and stops after 10 minutes in which nobody speaks (adjustable). Also for **audio played by other apps** (Android 10+) |
| As in Live Transcribe | Listens as soon as the app opens; **Clear** and **Hold**; pinch to change the text size; **typed replies**, shown large or read aloud; **vibrates when a name is said**; **sound labels** (music, doorbell, alarm, laughter and more); choice of microphone; search through all saved text; automatic deletion after some days; opens from Android's accessibility button. Not possible here: 120 languages, sign language, and a second screen on foldables |
| Languages | Bundled: English, Dutch, French, German, Turkish, and the others in the same packs (Ukrainian, Russian, Swedish, Norwegian, Danish, Icelandic, Afrikaans, Azerbaijani). More packs (75 languages in all) can be imported |
| Optional engines | For audio files and dictation, when you import a model. **whisper.cpp v1.9.5**: GGML Whisper tiny to large-v3-turbo, keyword boost, Silero VAD. **transcribe.cpp 0.4.2**: GGUF Parakeet (fast, 25 European languages), Moonshine, SenseVoice, Canary, Whisper GGUF and more. CPU, configurable threads and quality, auto or manual language |
| Long audio | Chunks cut at pauses, progress and ETA, cancel, resume after interruption, foreground service |
| Silence | Bundled **Silero VAD** skips silence (faster, no invented text in pauses). An energy endpointer auto-stops dictation |
| Who is speaking | Live text shows Speaker 1, Speaker 2, … by voice. Tap a label to name a person; the voice is recognised next time. Labels are corrected as the conversation goes on, a doubtful name has a question mark, and passages where two people talk at once are marked |
| People | The voice register: voiceprints (numbers, never sound) of people you named and, if you like, others it heard. Rename, join, forget, and save it to a file for another phone or Mac |
| Speakers in audio files | Optional **Sortformer** speaker model labels who is speaking. In the editor, rename speakers, merge two labels for one person, or move one part to another speaker. Exports include names |
| Vocabulary assistance | Prompt context (whisper), decoder keyword boost (whisper), native vocabulary lists (models that support them), local correction suggestions, exact replacements, filler and stutter removal, a punctuation hint per language. Each is labelled honestly |
| Voice input | System `RecognitionService`, `RECOGNIZE_SPEECH` popup (SwiftKey, website voice search), voice keyboard (for keyboards whose mic key switches to a voice keyboard, e.g. HeliBoard and FlorisBoard). Gboard can't use it |
| Audio files | Import from storage, the Share menu and "Open with": WAV, MP3, M4A/AAC, FLAC, OGG, OPUS, video sound |
| Copy and share | **Copy** and **Share** on the live screen and in History. Share hands a TXT, Word, subtitle, Markdown or JSON file to any app, such as Google Drive or OneDrive; hold a text in History to share several. The upload is done by that app, VoxNote has no internet access |
| Word list | **Add word** on the live screen works at once, also while listening. **Import** and **Export** (CSV or TXT) in My Vocabulary; **Full backup** in one file: keywords, replacements, names and, if you want, the named voices |
| Transcript | Edit, restore original, uncertain parts shaded, search, find and replace, tap to play, suggestions with accept/reject/undo. Export TXT, timestamped TXT, DOCX, SRT, VTT (speaker voice tags), Markdown, JSON |
| Shortcuts | Quick Settings tile and home-screen widget (one tap to listen), saved **modes** (model, language, vocabulary categories, speakers, filler removal) |
| Models | Import by copy or register in place. GGML and GGUF compatibility is read from the file, then confirmed by a real load. Speaker, VAD and LLM files are recognised. RAM check before loading. Optional Hugging Face catalogue opened in the browser |

## Documentation

* [docs/BUILDING.md](docs/BUILDING.md): build the APK
* [docs/MAC.md](docs/MAC.md): the version for macOS 12 (Monterey) and newer
* [docs/MODELS.md](docs/MODELS.md): get and import models from Hugging Face
* [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): how it works and what vocabulary assistance really does
* [docs/VOICE_INPUT.md](docs/VOICE_INPUT.md): dictating into other apps
* [docs/TESTING.md](docs/TESTING.md): automated tests and the airplane-mode checklist
* [docs/FEATURE_SOURCES.md](docs/FEATURE_SOURCES.md): which ideas came from which open-source projects

## Copyright and licences

Copyright © 2026–2027 Onur Ozkan. All rights reserved. Developer and owner of the intellectual property: Onur Ozkan. See [LICENSE](LICENSE).

This covers VoxNote's own code, screens, texts and documentation. The parts below were made by others and keep their own licences; the app
lists them under Settings › About VoxNote › Copyright and licences (`ui/LegalScreen.kt`, update it when a library or model is added).

Word lists (`app/src/main/resources/words`): made from [wordfreq](https://github.com/rspeer/wordfreq) (CC BY-SA 4.0), hunspell dictionaries and, for German, [german-wordlist](https://github.com/enz/german-wordlist) (CC0), see `tools/make_word_lists.py`. TinyASR (code and models): Apache 2.0 (`engine-tinyasr/src/main/rust/LICENSE`). Sound labels: YAMNet model by Google, Apache 2.0. Voices: CAM++ from 3D-Speaker, Apache 2.0, and segmentation 3.0 by pyannote, MIT, run by ONNX Runtime, MIT. whisper.cpp, ggml, transcribe.cpp and Silero VAD: MIT (licence files under
`*/src/main/cpp/third_party/`). Models you download carry their own licences: Whisper is MIT,
Parakeet is CC-BY-4.0, Sortformer uses the NVIDIA Open Model License. Test audio:
`app/src/test/resources/README.md`.
