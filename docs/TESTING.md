# Testing

As of version 2.4.1 the app has been tested with the automated tests below and on an Android emulator, not yet on a real phone.
[MAC.md](MAC.md) has the tests of the Mac version.

## Automated tests (JVM)
```bash
./gradlew :app:testDebugUnitTest
```
| Suite | Covers |
|---|---|
| `KeywordImportTest` | bulk paste from the spec (9 terms), bullets and comments, `keyword \| alts \| category` syntax, CSV (quotes, `;`/tab delimiters, BOM, header detection), duplicates (case/space/hyphen-insensitive, within the import and against existing), merging new spellings, 5 000-term performance, CSV/TXT export round trip |
| `CorrectionEngineTest` | listed spellings, acronym case, spacing/hyphens, fuzzy and sound-alike matches, no blind replacement of common words, no matching across punctuation, possessives, apply/locate after edits, 5 000-term performance |
| `PromptBuilderTest`, `SimilarityTest`, `CleanSegmentsTest` | token budget, ranking, context, distance and phonetic keys, glossary-echo and loop filtering |
| `AudioFileTest` | WAV write/read, crash-safe headers, streaming headers, 48k/44.1k→16k resampling (accuracy and anti-aliasing), downmix, chunk cuts in silence, plan persistence |
| `ModelInspectorTest` | GGML Whisper detection (size, quantization, language), GGUF/safetensors/PyTorch/HTML/truncated rejection, memory verdicts |
| `ExportersTest` | SRT, VTT, TXT, timestamped TXT, DOCX (valid ZIP, well-formed escaped XML) |
| `VocabularyRepositoryTest`, `TranscriptionRepositoryTest` (Robolectric + Room) | CRUD, duplicates, 2 000-keyword import, merge, search, categories; accept/reject/undo/stale suggestions, find and replace, export, queue, resume and restart, interruption marking, delete |
| `NativeEngineHostTest` | **the real JNI + whisper.cpp code and a real model**: auto language detection, JFK transcription, token counting, prompt and boost, a 72 s file in 3 chunks with continuous timestamps, cancellation, **Silero VAD** (8 s of leading silence skipped, timestamps preserved), segment confidence |
| `TextCleanupTest`, `EnergyEndpointerTest`, `GgufInspectorTest`, `SpeakerAndVocabularyTest` | filler removal (language-gated), stutters, replacements, the language starter; speech start/end, noisy backgrounds, timeouts, silence trimming; GGUF classification (speech, speaker, LLM, damaged); speaker assignment; vocabulary following engine capabilities |
| `TranscribeCppHostTest` (native) | **real transcribe.cpp JNI**: Parakeet transcribes JFK, GGUF inspection of real files, Sortformer separates two voices |
| `LiveControllerTest` | real recogniser and database: deleting History while listening, after a stop, Clear, typed replies, not hearing its own voice, a named voice recognised in the next conversation |
| `LiveTranscriberTest` | live text with a scripted recogniser: partial and final words, paragraphs, switching language without losing text, unsure detection, long silence, a phone that is too slow, pause and continue, engine failure, vocabulary on live text, clear, typed replies, name alerts, sound label choice |
| `TinyAsrHostTest` (native) | **the real TinyASR library and models**: text grows while JFK speaks, an English–Dutch–English conversation, audio files, importing a language pack |
| `SpeakersTest` | the voice models against their Python originals, numbering, saved voices, the second look, people talking at once, splitting text at a change of speaker, joining voices, failing models |
| `RegisterTest` | what the register learns and does not, corrections, joining, forgetting, the file to another device and damaged files |
| `SpeakerRecordingsTest` (native) | right person per word on your own recordings, see *Measured speakers* |
| `UpgradeTest` | the word list and settings survive the update from 2.1 |
| `ShareFilesTest` | the files Google Drive, OneDrive or mail receive from *Share*, several at once, equal titles; Excel encodings of an imported word list |
| `EndToEndPipelineTest` (Robolectric + native) | import model, verify, import audio, transcribe with vocabulary, suggestions, export; cancel mid-run then resume without duplicates |

The native suites need the JNI library built for your computer and a model:
```bash
cmake -S app/src/main/cpp -B build-host -G Ninja -DCMAKE_BUILD_TYPE=Release
```
```bash
cmake --build build-host
```
```bash
curl -L -o ggml-tiny.bin https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.bin
```
```bash
./gradlew :app:testDebugUnitTest -Pnative.lib.path=$PWD/build-host/libtranscriber_jni.so -Ptest.model.path=$PWD/ggml-tiny.bin
```
For TinyASR:
```bash
cmake -S engine-tinyasr/src/main/cpp -B build-host-tiny -G Ninja -DCMAKE_BUILD_TYPE=Release && cmake --build build-host-tiny
```
```bash
./gradlew :engine-tinyasr:fetchTinyAsrModels :app:testDebugUnitTest --tests '*TinyAsrHost*' -Ptiny.lib.path=$PWD/build-host-tiny/libtinyasr_jni.so -Ptiny.models.path=$PWD/engine-tinyasr/build/generated/assets/fetchTinyAsrModels/tinyasr
```
For transcribe.cpp and VAD:
```bash
cmake -S engine-transcribe/src/main/cpp -B build-host-tc -G Ninja -DCMAKE_BUILD_TYPE=Release
```
```bash
cmake --build build-host-tc --target transcribe_jni
```
Then add `-Ptc.lib.path=$PWD/build-host-tc/libtranscribe_jni.so -Ptc.model.path=parakeet-tdt_ctc-110m-Q8_0.gguf
-Ptc.diarize.path=diar_streaming_sortformer_4spk-v2.1-Q8_0.gguf -Pvad.model.path=app/src/main/assets/vad/ggml-silero-v6.2.0.bin`.

Without those properties the native suites are skipped. No test uses the network. Unit tests run on a
Java 17 runtime (Robolectric 4.9); Gradle provisions one automatically if needed.

## Measured live accuracy
12 clips per language from [FLEURS](https://huggingface.co/datasets/google/fleurs), streamed through `LiveTranscriber` on a
4-core computer. Word error rate counts number formatting and spelling variants as errors. The sample is small, so treat
it as an indication.

| Language | Language chosen | Automatic (4 languages) | Wrong language |
|---|---|---|---|
| English | 10.1 % | 10.5 % | 0 of 12 |
| Dutch | 9.0 % | 8.6 % | 0 of 12 |
| French | 4.8 % | 4.8 % | 0 of 12 |
| German | 6.9 % | 7.3 % (5 languages) | 0 of 12 |
| Turkish | 11.3 % | 10.8 % | 0 of 12 |

## Measured vocabulary in live text
28 sentences spoken by a synthetic English voice, each with one rare name or drug; medium boost (2.0). The matching
rules were set on 12 of them, the other 16 were new.

| | Right |
|---|---|
| No vocabulary | 6 of 28 |
| Only matched in the text afterwards | 13 of 28 |
| Listened for, in a list of 500 | 17 of 28 |
| Both, as in the app | 19 of 28 |

* 500 phrases instead of 64: the same speed, and word errors on 30 English FLEURS clips stayed between 5.7% and
  6.1%. On 60 clips (English and Dutch, 200 phrases) one keyword was put in that was not said ("Biden" for
  "Tibetan"); with 500 phrases only the English clips were counted to the end, with the same one.
* Boost with 12 phrases: Low 8, Medium 10, High 11 of 12 right. High put in 3 Dutch keywords that were not said in
  60 clips, the others none. So Medium is the default. This was measured with TinyASR, not with Whisper, which uses the same setting for
  imported models.
* Names changed by mistake in 2,305 FLEURS sentences: 3 of 109 names while the rules were being set (2 after the
  last change), and with 105 other names only "Kruger" to a listed "Krüger".
* A synthetic voice is easier than a room with people. None of this was measured on a phone.

## Measured speakers
Limits were chosen on 6 AMI meetings (one distant microphone, 15 minutes each) and 44 VoxConverse talk shows and debates, then
checked on other recordings. Share of the time at which the right person was shown, where one person spoke:

| | Chosen on | Other recordings |
|---|---|---|
| Meetings, 4 people, one distant microphone | 93 % | 90 % (6 meetings, 80 to 99 %) |
| Talk shows and debates, 1 to 15 people | 98 % | 97 % (22 recordings, 88 to 100 %) |

This is the first look, as the words appear. On average it finds about one voice too many in a meeting. Through the whole app with TinyASR (the first
4 minutes of six of the other recordings): 81 and 92 % of words in meetings, 95 to 99 % in talk shows, with the voice models busy 2 to 7 % of
the time on one core of a computer. Almost all of this is English. The model was also compared on MLS audiobooks: different people stayed under 0.49 in Dutch, French and German (8 or 9 speakers each). Turkish was not measured. Words spoken through each other are not counted and will often go to one person.

**With the second look** (from 2.4), same recordings, every second talk show:

| | Right before | Right after | Number of people wrong by |
|---|---|---|---|
| Meetings it was tuned on | 93.4 % | 95.8 % | 0.2 |
| Other meetings | 90.1 % | 94.1 % | 0.5 |
| Talk shows | 97.2 % | 97.4 % | 0.4 |

After the first minute of a meeting 92.5 instead of 86.1 % is right. **Talking at once** is found in about half of the time it happens (46 to 58 %);
when it is marked, that is right 87 to 88 % of the time. Short interjections are not marked.

**The register**, over 12 meetings one after the other, with 21 people: 26 of 31 returning people recognised for sure, nobody by a wrong name
(one wrong name with a question mark), none of 18 new people taken for somebody else, and 21 entries in the end. The best likeness of a new person was 0.50. Same room and microphone, mostly English:
expect less elsewhere.

Saved voices: nine pairs of the same person in two meetings had a likeness of 0.64 or more after 4 prints; different people in one
room reached 0.47 in 99 % of pairs and 0.58 at most. This was the same room and microphone, so expect less elsewhere; naming somebody again adds a print.

To measure your own recordings: `./gradlew :app:testDebugUnitTest --tests '*SpeakerRecordings*' -Pspeakers.path=DIR` with the TinyASR
properties above, where DIR has `NAME.wav` (16 kHz mono) and `NAME.txt` (`start end person` per line, in seconds).

## Measured sound labels
The limits in `SoundChoice` were set on 300 clips of [ESC-50](https://github.com/karolpiczak/ESC-50) (6 of each kind): dogs, cats, sirens,
snoring and toilet flushes 6 of 6, knocking, alarm clocks and birds 5 of 6, rain 4 of 6, baby crying 5 of 6 as crying or laughter;
laughing only 2 of 6 and sneezing 2 of 6. On 360 FLEURS speech clips (63 minutes) one false label appeared.
These are the same clips the limits were chosen on, so expect a little less in practice.

## On-device checklist (airplane mode)
Turn on **airplane mode** (Wi-Fi and mobile data off) before step 1.

1. Open VoxNote → Listen → speak: words appear while you speak. Switch between two of *My languages*. Turn the screen off and on. Stop → the text is in History.
2. Models → Import `ggml-base.en.bin` (or any model) from Downloads → *Compatible · verified*.
3. Live: pause, then listen again → the conversation continues. Share, copy, Clear, Hold, Type (show large, read aloud).
   Close the app and open it → it listens at once. Turn the phone after Stop → it does not start by itself.
   Delete all history while listening → the screen is empty and new words appear.
   Two people talk in turns → *Speaker 1* and *Speaker 2*. Tap a label, give a name, Clear, talk again → the name comes back.
   Let a call come in while listening → the screen says there is no sound, and after the call a mark is in the text.
   Say nothing for 10 minutes with the screen off → the microphone symbol goes and a notification says so.
4. Audio files → choose an MP3/M4A file → START → progress, part x/y and ETA → open the transcript.
5. Share an audio file from a file manager to VoxNote → it imports and opens the Audio files screen.
6. My Vocabulary → paste a list of 9 terms → *9 new* → add. Import a CSV. Export CSV.
7. Add `Thermo Fisher` with the alternative `thermofisher`, transcribe a sentence that says it, and check the suggestion or automatic correction. Undo it.
8. Transcript → edit a part, find and replace, export TXT/DOCX/SRT/VTT, share.
9. History → reopen, delete.
10. Large file: a 1–2 h audio file, cancelled halfway → *Resume* continues → completes.
11. Low memory: try `large-v3` on a 4 GB phone → refused with an explanation, no crash.
12. Force-stop the app during a transcription → reopen → *Interrupted* → Resume.
13. Settings → Delete all app data → everything is gone.
14. Voice input: Settings › Voice input › Try voice input → speak → text shown. In SwiftKey (or a browser's voice search), tap the mic → VoxNote panel → text inserted. Enable the VoxNote keyboard, switch to it from HeliBoard, dictate.
15. Models → import `parakeet-tdt_ctc-110m-Q8_0.gguf` → *Compatible · verified* (transcribe.cpp) → transcribe a file with it.
16. Import the Sortformer model → transcribe a two-person conversation with *Identify speakers* → rename and merge speakers → export VTT and Markdown.
17. Live › phone audio → play a podcast → text appears.
18. Quick Settings tile and home-screen widget start listening. Save a mode on the Audio files screen and apply it.
