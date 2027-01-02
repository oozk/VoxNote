# VoxNote as one HTML file

`web/` builds a page that holds the speech engine, the models and the screen, for PCs where no program may be installed.
It is opened from disk (`file://`); nothing is downloaded and the page's own policy blocks every connection.

    rustup target add wasm32-unknown-unknown
    python3 web/build.py MODELS_DIR VoxNote.html            # all four packs, about 212 MB
    python3 web/build.py MODELS_DIR VoxNote.html en-ru-uk   # one pack, about 56 MB

MODELS_DIR is `assets/tinyasr` of a built APK. The vendored TinyASR compiles unchanged; `web/rust` only adds the clock.

Found on 2027-01-02, Chrome and Edge 159 on Linux, sound played into the browser's simulated microphone:

* Opened from disk, the page gets the microphone, a worker and WebAssembly. It gets no SharedArrayBuffer, so one thread.
* An AudioWorklet loads from a `data:` address but not from `blob:` there.
* The microphone question comes back at every opening, also after "Allow while visiting the site".
* `localStorage` stays after closing, and is shared by all HTML files opened from disk in that browser profile.
* Keeping up: 47 to 65% of one core of a 2.1 GHz Xeon, never more than 1.8 s behind, low-CPU setting as on the phone.

Not in it: who is speaking, sound labels, automatic language, audio files, a history of several texts. Not tried: Windows, a
real microphone, managed browsers.
