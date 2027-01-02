# Architecture

This describes the Android app. The Mac version compiles the same Kotlin files; [MAC.md](MAC.md) says what it replaces.

```
UI (Jetpack Compose, Material 3) · Voice popup · Voice keyboard (IME) · RecognitionService · QS tile · widget
 ├─ Live (start) · Audio files · My Vocabulary · Models · History · Settings · Transcript editor
 │
 ├─ LiveController ◄─ 16 kHz audio ─ LiveTranscriptionService (microphone) / DeviceAudioCaptureService (phone audio)
 │    └─ LiveTranscriber (pure Kotlin) ─ TinyLiveBackend ─ TinyAsrRuntime → libtinyasr_jni.so → TinyASR (Rust)
 │
 ├─ Repositories (Room DB: keywords, categories, models, transcriptions, segments, suggestions, settings)
 │
 └─ TranscriptionService (audio files: foreground service, progress, cancel)
      └─ TranscriptionRunner ── AudioDecoder · ChunkPlanner
            └─ ChunkedTranscriber (pure Kotlin) ── PromptBuilder · CorrectionEngine
                   └─ SpeechEngine ┬ TinyAsrEngine → TinyASR (built in, default)
                                   ├ WhisperEngine → whisper.cpp (optional)
                                   └ TranscribeCppEngine → transcribe.cpp (optional)
                      SpeakerDiarizer (Sortformer, transcribe.cpp) · Silero VAD
```

Everything below the UI that does not need Android (engine interface, chunking, vocabulary
matching, prompt building, export, WAV handling) is plain Kotlin, so JVM tests can exercise it,
including against the real native library.

## Live text
* **Nothing is recorded.** Microphone samples go from `AudioRecord` to the recogniser. In memory, only the audio of the
  current stretch of speech is kept (usually one sentence), so it can be read again in another language, and the last 30 s to tell voices apart.
* **TinyASR** (module `engine-tinyasr`) writes *partial* words at once, re-reads the open sentence with more context and
  then *commits* it. Committed text never changes again. The session gets a clock, so a slow phone refreshes the text
  less often instead of falling behind. If more than 30 s are waiting, the oldest audio is skipped and the screen says so.
* **Automatic language.** TinyASR recognises one language per session. Its detector (tinylid) listens to the current
  stretch after 1, 2, 5, 10 and 20 s of speech and at each sentence end, choosing only among *My languages*. When it is
  sure enough, that stretch is taken back and transcribed again in the other language.
* **My Vocabulary.** Up to 500 terms bias TinyASR's search (strength set in Settings), which *can* change
  what is recognised. Words added while listening are passed to the running session. Listed spellings, replacements and filler removal are applied to partial and final text.
* **Saving.** Text is saved to History every 10 s and at stop, unless turned off. Edits made there are kept.
* A loaded language pack uses about 120 MB. Up to two idle packs stay loaded for quick switching.

**Opening the app.** `MainActivity` tells an opening apart from turning the phone and from coming back from VoxNote's own
file picker or share list; only an opening starts the microphone. More than 30 minutes after the last words it starts a
new conversation.

**Deleting and clearing.** `LiveTranscriber.clear()` empties the text at once, drops waiting audio and opens a new
recogniser session, so nothing said before comes back. `LiveController` also does this when the text it is saving is
deleted in History; before 2.1 the next save brought such a text back.

**Typed replies** are paragraphs with `typed = true`, saved as speaker "Me". While one is read aloud the microphone is
ignored. Only offline voices of the phone are used, because the voice belongs to another app that may have internet access.

**Sound labels.** `SoundLabels` runs YAMNet (ONNX Runtime, 4 MB, 1 thread, background priority) on 0.975 s windows, twice a
second. `SoundChoice` maps its 521 classes to 24 names, each with its own limit. Labels are shown, never saved.

### Storage
Language packs and models are stored in the APK as they are and read there (`TinyPackStore`: "file|first byte|length"), so nothing is unpacked.
Up to 2.3 each language was on the phone twice. Weights of the three ONNX models are 16-bit (`tools/shrink_models.py`), with the same results. R8
leaves out unused code without changing the rest. What grows with use: texts (about 1 KB a minute of talk), the register, and audio files you import.

### My Vocabulary in live text
TinyASR listens for up to 500 phrases (`MAX_EXPLICIT`, a local change of the vendored library). `ActiveTerms`
chooses them when the list is longer: names to warn for, starred keywords, keywords heard in this conversation,
keywords heard most before, then the newest. All keywords correct the text afterwards (see below), so the others
still work. The screen My Vocabulary marks the active ones.

### Every way of ending
`LiveController.attach` takes the way to close the microphone. `end()` calls it first, so a stop, deleting all data,
an error and ten minutes without speech (`stopAfterMinutes`) all close it. `MicCapture` notices when Android gives
the app silence (a call, a muted microphone); the live screen and the notification say so and the text gets a mark.
When listening ends without the user asking, a notification offers to listen again.

### Saving next to the user's edits
`LivePlan` decides how a save changes the rows in History. A row with `edited = 1` is never written over; words that
were said after it in the same paragraph become a row of their own.

## Who is speaking in live text
* `SpeakerTracker` gets the same audio as the recogniser and the times of its words. Every 0.75 s it takes 1.5 s of sound
  *in which words were recognised* and turns it into a voice print of 192 numbers with CAM++ (3D-Speaker, 15 MB, ONNX
  Runtime, 1 thread, background priority). Silence costs nothing. At most 30 s of sound is held in memory.
* `Voices` groups the prints: a print joins the voice it is most like (from 0.45 likeness), three prints that are alike but
  like nobody else become a new voice, and two voices that turn out to be alike (from 0.7) are joined. So a new person is
  recognised after about 3 s of speech, and their first words are relabelled then.
* `SpeakerTurns` divides a paragraph's words. A change moves to the nearest sentence end or pause, and a word or two within
  somebody's sentence is ignored. `LiveTranscriber` keeps the times of its words, so text can still be split afterwards.
* **Second look** (`SecondLook`). Every 5 s, pyannote segmentation 3.0 (3 MB) hears in the last 10 s who of up to three people speaks when,
  also through each other. Each of them gets a print from the sound in which only they speak. All prints of the conversation are then grouped
  anew (average-linkage clustering), which corrects labels that were shown before; numbers and names stay with the voice that had them most.
  It runs at most every 10 s and takes at most a fiftieth of the time, and is left out when the recogniser is more than 3 s behind or the phone is hot.
* **People talking at once.** Two or more words that two people speak through become a paragraph of their own, "Anna and Ben at once".
  The sound is not separated, so words of one of them can be missing.
* **Names and doubt.** A voice with 0.6 likeness to somebody in the register gets that name with a question mark, without one from 0.7.
  A name given or removed by the user is not changed automatically.
* If a model cannot be loaded, text goes on without labels, or without the second look.

### The voice register
The `voices` table, screen *People*. Per person up to six voiceprints (192 numbers each, never sound), prints that were mistaken for this
person, when and in which text they were heard last. About 1 to 9 KB per person.
* **Learns when a conversation ends** (`Voices.lessons`): people it is sure of, after 10 s of speech or more. Of prints that are nearly the same one
  is made. Voices without a name are kept after 20 s as "Voice 7" (setting *Remember voices without a name*) and forgotten after 90 days without being heard.
* **Corrections.** "No, somebody else" or another name saves the print as *not* this person, so the mistake is not repeated. Naming "Voice 7"
  also puts the name into the texts where it says Voice 7.
* **The file** (`VoiceFile`, JSON) has names, prints and dates, and the name of the voice model, as prints of another model mean nothing. Importing adds
  prints to people who are there by name and voice, or surely by voice (0.8), and never removes anybody. The full backup contains the same list.
* Saved texts use the same numbers (typed replies are 0, "Me"; in 2.1 they were 1). A speaker corrected in History while
  listening stays corrected.

## Optional inference engines
* **whisper.cpp** (module `app`, `libtranscriber_jni.so`) runs Whisper GGML `.bin` files. It supports
  the prompt, the decoder keyword boost, Silero VAD and per-segment confidence.
* **transcribe.cpp** (module `engine-transcribe`, `libtranscribe_jni.so`) runs GGUF speech models
  (Parakeet, Moonshine, SenseVoice, Canary, Granite, Qwen3-ASR, Whisper GGUF, …) and the Sortformer
  speaker model. Weights are memory-mapped (clean, file-backed pages, which Android's low-memory
  killer does not count as app memory). Prompt and vocabulary-list support depends on the model
  family. The engine reports its `EngineCapabilities`, and VoxNote only uses what the model supports.
* Each engine is its own shared library with a **private copy of ggml** (`--exclude-libs,ALL`, no
  exported ggml symbols), so the two versions never clash in one process.
* `ModelInspector` reads GGML headers and GGUF metadata (`general.architecture`, languages, licence)
  to choose the engine and the role (speech / speaker), and to reject LLMs, VAD and language-ID files.

## Inference engine details (whisper.cpp)
* whisper.cpp **v1.9.5** with ggml, **CPU backend only**, built from vendored sources with CMake.
  The arm64 build targets `armv8.2-a+fp16+dotprod`.
* **Why no GPU/NNAPI:** ggml has no NNAPI backend. Its Vulkan backend is not reliable for Whisper
  on mobile GPUs (driver-specific failures on Adreno/Mali). The spec allows acceleration only
  "where genuinely supported and stable", so it is not enabled. Flash attention on the CPU is
  enabled by default.
* JNI threading: ggml's worker threads are never attached to the JVM. Cancellation and progress
  go through `std::atomic` fields. New-segment callbacks run on the calling (attached) thread, and
  the code checks this. Invalid UTF-8 at token boundaries is converted safely.
* Only one model is in memory at a time (`EngineManager`). Before loading, RAM is estimated
  (file size plus a per-size overhead from whisper.cpp's memory table) and compared with
  `ActivityManager.MemoryInfo`. The model is released on `onTrimMemory` when idle.

## Long audio, progress and recovery
1. Audio is decoded once to a 16 kHz mono 16-bit WAV in app storage. WAV files already
   in this format are not converted.
2. `ChunkPlanner` splits it into parts of about N seconds (default 120 s), moving each cut to the
   quietest 100 ms frame within the 4 s before it.
3. Each part is read from disk on demand, so memory is bounded by one part. The language detected
   in the first part is reused, and the previous part's tail is passed as context.
4. **After each part**, its segments, suggestions and the job's resume point (`nextChunk`) are
   written in one database transaction.
5. On a crash, reboot or cancel, completed parts are kept. On the next start, jobs left
   "running" are marked *Interrupted*, and **Resume** continues from the next part.
6. Leftover temporary files (`.part` copies, stale decodes, old exports) are removed at startup.

## Vocabulary assistance: what it really does
Three separate mechanisms, each with its own setting. This section is about the optional engines;
TinyASR's term biasing is described under Live text. **None of these is acoustic-model biasing.**

0. Which of the mechanisms below apply depends on the model's engine: whisper.cpp supports 1 and 2;
   transcribe.cpp models use 1 and/or a native vocabulary list where the family supports them (Parakeet
   accepts a vocabulary list but no prompt); 3 always applies. The transcript records what was used.
1. **Prompt context (decoder conditioning).** A `Glossary: term, term, …` text is passed as
   whisper's `initial_prompt` and re-applied to every 30 s window (`carry_initial_prompt`). The
   decoder then tends to spell those terms the same way. The budget is about 200 tokens, counted
   with the model's own tokenizer. Terms are ranked: starred, then already heard in this
   recording, then often found in past transcripts. With thousands of keywords, the most relevant
   ones are chosen per part. Segments that only echo the glossary (a known Whisper failure during
   silence) are dropped.
2. **Decoder keyword boost.** whisper's `logits_filter_callback` gets a token trie of the top
   keywords. When the tokens decoded so far match the start of a keyword, the next keyword token
   gets a logit bonus (Low = +1.5, i.e. about 4.5× the odds). A smaller bonus applies to a
   keyword's first token. This is a text-level nudge, like shallow fusion. Higher levels can insert
   keywords that were not said, and the settings say so.
3. **Local text post-processing (`CorrectionEngine`).** After each part, the text is compared
   with the vocabulary:
   * exact match of a listed alternative spelling (confidence 0.98)
   * same letters with different capitals, spaces or hyphens (0.97; only 0.45 when the word is an
     ordinary word in the spoken language such as "apple", so it is not shown)
   * similar spelling (Damerau–Levenshtein ≥ 0.85) or a sound-alike key; never above 0.94
   * guards: no fuzzy matching under 5 letters, no matching across punctuation, no turning one
     keyword into another, possessives kept, overlaps resolved by confidence
   * a *clear misspelling* is applied like an exact match: no ordinary word in the spoken language
     and no known name (`resources/words`), 6 letters or more, very close to one keyword only
   Suggestions are stored separately. The original transcript is kept (`originalText`). By default
   matches from 0.95 on and clear misspellings are applied automatically, and each can be undone.
   Everything else waits for Accept/Reject. Automatic corrections can be turned off.

## Silence and endpointing
* **Silero VAD v6.2** (0.9 MB, bundled in `assets/vad`) is passed to whisper.cpp
  (`params.vad`). Only detected speech is decoded, and timestamps are mapped back to the original
  audio. It's faster, and it stops Whisper inventing sentences in long pauses.
* `EnergyEndpointer` (20 ms frames, adaptive noise floor = 10th percentile of the last 2 s, +10 dB
  speech threshold) ends dictation after a pause. `speechRange()` trims long leading and trailing silence before dictation is transcribed.

## Voice input for other apps
`VoiceInputSession` records into memory, ends on a pause, trims silence, transcribes with the default
model and vocabulary, applies auto-apply corrections, replacements and filler removal, then returns the
text. Three front ends share it: `RecognizeActivity` (RECOGNIZE_SPEECH popup), `VoiceRecognitionService`
(SpeechRecognizer) and `VoiceKeyboardService` (IME). Only one session runs at a time.

## Audio from other apps
`DeviceAudioCaptureService` uses Android playback capture (MediaProjection) and feeds the same live transcription. It is
not recorded either. Apps can opt out of capture.

## Speakers in audio files
After transcription, if *Identify speakers* is on and a Sortformer model is installed, the audio is
diarized in 15-minute windows. Segments get the speaker with the largest time overlap, and speakers
are numbered in order of appearance. Numbering is consistent within a window; a later window may
assign new numbers, which "Merge" in the editor fixes. Names live on the transcript and are used by
all exports (VTT uses `<v Name>` voice tags).

## Text pipeline (after each part)
engine text → auto-applied corrections (≥ threshold) → word replacements → filler/stutter removal.
The engine's text is kept as `originalText`, and suggestions remain reviewable.

## Privacy
* No `INTERNET` or `ACCESS_NETWORK_STATE` permission (explicitly removed in the manifest; check
  with `aapt2 dump permissions`).
* `allowBackup=false`, and data-extraction rules exclude everything from cloud and device transfer.
* Files live in app-private storage. Data leaves only when you export or share.
* Permissions: `RECORD_AUDIO`, foreground-service types (microphone, dataSync, mediaProcessing,
  mediaProjection for device-audio captions), `POST_NOTIFICATIONS`, `WAKE_LOCK`.
