#!/usr/bin/env python3
"""Builds VoxNote as one HTML file: python3 web/build.py MODELS_DIR OUT.html [PACK ...]

MODELS_DIR holds the .tzf packs and silero_vad.onnx, as in the APK (assets/tinyasr). Needs Rust with the target
wasm32-unknown-unknown. Without PACK: every pack known below that is in MODELS_DIR.
"""
import base64, json, os, subprocess, sys
from pathlib import Path

WEB = Path(__file__).resolve().parent
PACKS = {
    "en-ru-uk": [["en", "English"], ["ru", "Russian"], ["uk", "Ukrainian"]],
    "nl-sv-no-da-is-af": [["nl", "Dutch"], ["sv", "Swedish"], ["no-Bokmål", "Norwegian (Bokmål)"], ["no-Nynorsk", "Norwegian (Nynorsk)"],
                          ["da", "Danish"], ["is", "Icelandic"], ["af", "Afrikaans"]],
    "fr-de": [["fr", "French"], ["de", "German"]],
    "tr-az": [["tr", "Turkish"], ["az", "Azerbaijani"]],
}


def wasm(name, features):
    target = WEB / "rust" / "target" / name
    env = dict(os.environ, RUSTFLAGS=f"-C target-feature={features} -C link-arg=-zstack-size=4194304")
    subprocess.run(["cargo", "build", "--release", "--target", "wasm32-unknown-unknown", "--target-dir", str(target)],
                   cwd=WEB / "rust", env=env, check=True)
    return (target / "wasm32-unknown-unknown/release/voxnote_web.wasm").read_bytes()


def main():
    models, out = Path(sys.argv[1]), Path(sys.argv[2])
    names = sys.argv[3:] or [p for p in PACKS if (models / f"{p}.tzf").exists()]
    legal = WEB.parent / "app/src/main/resources/legal"
    licences = (legal / "notice.txt").read_text() + "\n\n" + (WEB / "licences.txt").read_text() + "\n\n" + (legal / "apache-2.0.txt").read_text()
    assert "</script" not in licences.lower()
    page = (WEB / "page.html").read_text()
    page = page.replace("/*PACKS*/[]", json.dumps([{"name": n, "languages": PACKS[n]} for n in names], ensure_ascii=False))
    head, tail = page.split("<!--DATA-->")

    def text(id, s):
        return f'<script type="text/plain" id="{id}">{s}</script>\n'.encode()

    def data(id, b):
        return b'<script type="text/plain" id="' + id.encode() + b'">' + base64.b64encode(b) + b"</script>\n"

    with open(out, "wb") as f:
        f.write(head.encode())
        f.write(text("worker", (WEB / "worker.js").read_text()))
        f.write(text("capture", (WEB / "capture.js").read_text()))
        f.write(text("licences", licences))
        f.write(data("wasm-fast", wasm("fast", "+simd128,+relaxed-simd")))
        f.write(data("wasm", wasm("plain", "+simd128")))
        f.write(data("vad", (models / "silero_vad.onnx").read_bytes()))
        for n in names:
            f.write(data(f"pack-{n}", (models / f"{n}.tzf").read_bytes()))
        f.write(tail.encode())
    print(out, round(out.stat().st_size / 1e6, 1), "MB")


main()
