# TinyASR (vendored)

Source: https://github.com/dkaraush/tinyasr, commit `82df8aaa266baacd80f54f80459028dd24e55b31` (library version 10).
It is the library behind https://huggingface.co/TelegramMessenger/TinyASR. Licence: Apache 2.0 (`LICENSE`).

Copied: `src/`, `include/`, `Cargo.toml`, `LICENSE`, `README.md`, `models.json`. Not copied: `models/` (downloaded and
checked by Gradle, see `engine-tinyasr/build.gradle.kts`), `web/` and the benchmark pages.

Changed: two functions added at the end of `src/ffi.rs`, `tinyasr_session_set_phrases` and `tinyasr_file_set_phrases`.
They expose the existing Rust function `set_context_phrases` to C, so My Vocabulary terms are passed exactly as typed.
`open_part` and `read_part` in `src/model.rs`: a path can be "file|first byte|length", so a model is read where it is in the APK.
`MAX_EXPLICIT` added in `src/context.rs`: 500 explicit phrases instead of 64, measured in `docs/TESTING.md`.
