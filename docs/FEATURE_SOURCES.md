# Where VoxNote's features come from

The following open-source projects were reviewed for features VoxNote could adopt. Ideas were
re-implemented from scratch. No code was copied from GPL projects (VoiceInk, FluidVoice). The MIT
libraries whisper.cpp and transcribe.cpp are vendored with their licences.

| Feature in VoxNote | Inspired by |
|---|---|
| Streaming speech engine, language detector, context biasing (vendored, Apache 2.0) | dkaraush/tinyasr (Telegram) |
| Telling voices apart live (CAM++ model, Apache 2.0) | modelscope/3D-Speaker; ONNX file from k2-fsa/sherpa-onnx |
| Second look and people talking at once (segmentation 3.0 model, MIT) | pyannote/segmentation-3.0; ONNX file from k2-fsa/sherpa-onnx |
| Sound labels (YAMNet model, Apache 2.0) | Google Live Transcribe; model from tensorflow/models |
| Live screen: large text, follows the speaker, text only | Google Live Transcribe |
| Three-way voice input (popup, RecognitionService, voice keyboard), keyboard compatibility notes | notune/android_transcribe_app |
| transcribe.cpp engine (GGUF, Parakeet, Sortformer), browser-only model downloads | notune/android_transcribe_app, cjpais/Handy |
| Adaptive-noise-floor endpointer, silence trimming | notune/android_transcribe_app |
| Silero VAD to skip silence | cjpais/Handy |
| Language-gated filler removal and stutter collapse | cjpais/Handy |
| Exact word replacements | Beingpax/VoiceInk |
| Per-language punctuation starter prompt | Beingpax/VoiceInk |
| Modes (saved presets) | Beingpax/VoiceInk (Power Mode) |
| Speaker labels with rename/merge, Markdown/JSON export | altic-dev/FluidVoice (FluidMeet) |
| Confidence shading, speaker colours | google/live-transcribe-speech-engine |
| Quick Settings tile, home-screen widget | the phone equivalent of desktop shortcuts (Handy, VoiceInk) |

Deliberately not adopted: cloud speech APIs (live-transcribe-speech-engine), cloud AI clean-up and
screen context (VoiceInk, FluidVoice), TensorFlow Lite Whisper (vilassn/whisper_android: weaker than
whisper.cpp), and on-device LLM clean-up (too large for most phones today).
