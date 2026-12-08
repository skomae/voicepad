"""The language setting reaches the recognisers that take one, and English is the default.

    python linux/tests/language_test.py
"""

import os
import sys
import tempfile
import types
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

import sherpa_onnx  # noqa: E402

from voicepad import engine, models  # noqa: E402

WHISPER_EN = models.BY_KEY["WHISPER_TINY_EN"]
from voicepad.settings import Settings  # noqa: E402


def check(name: str, ok: bool, detail: str = ""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail and not ok else ""))
    if not ok:
        sys.exit(1)


tmp = Path(tempfile.mkdtemp(prefix="vp-lang-"))

# English unless the user says otherwise.
check("the default language is English", Settings(base=tmp).language == "en", Settings(base=tmp).language)
Settings(base=tmp).language = "ZH"
check("the setting is stored lower-cased", Settings(base=tmp).language == "zh")
Settings(base=tmp).language = ""
check("an empty language means let the model decide", Settings(base=tmp).language == "")

# A model folder that satisfies the loader without being a model.
fake = tmp / "model"
fake.mkdir()
for name in ("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx"):
    (fake / name).write_bytes(b"not a model")
(fake / "tokens.txt").write_text("a 0\n")

calls: dict[str, dict] = {}
recognizer = sherpa_onnx.OfflineRecognizer
original = {name: getattr(recognizer, name) for name in
            ("from_whisper", "from_sense_voice", "from_transducer")}


def record(label):
    def factory(*args, **kwargs):
        calls[label] = kwargs
        return types.SimpleNamespace(create_stream=lambda: None, decode_stream=lambda s: None)
    return factory


for label, name in (("whisper", "from_whisper"), ("sense", "from_sense_voice"), ("transducer", "from_transducer")):
    setattr(recognizer, name, record(label))

try:
    engine.SherpaEngine(WHISPER_EN, fake, "en")
    check("whisper is told the language", calls["whisper"].get("language") == "en", str(calls["whisper"].get("language")))
    engine.SherpaEngine(WHISPER_EN, fake, "")
    check("an empty language leaves whisper auto-detecting", calls["whisper"].get("language") == "")

    engine.SherpaEngine(models.SENSE_VOICE_MODEL, fake, "zh")
    check("sense voice is told the language", calls["sense"].get("language") == "zh")
    engine.SherpaEngine(models.SENSE_VOICE_MODEL, fake, "")
    check("sense voice falls back to auto", calls["sense"].get("language") == "auto")

    engine.SherpaEngine(models.PARAKEET_V3, fake, "en")
    check("parakeet has no language parameter to set", "language" not in calls["transducer"],
          str(calls["transducer"].keys()))

    # Auto decides per utterance, so its sense voice must stay on auto.
    directory = models.directory
    models.directory = lambda choice: fake
    try:
        auto = engine.load(models.BY_KEY["AUTO_ASIAN"], "en")
    finally:
        models.directory = directory
    check("auto is an AutoEngine", isinstance(auto, engine.AutoEngine))
    check("auto keeps sense voice detecting the language", calls["sense"].get("language") == "auto",
          str(calls["sense"].get("language")))
    check("auto still gets the parakeet", isinstance(auto.parakeet, engine.SherpaEngine)
          and auto.parakeet.choice.key == models.PARAKEET_V3.key)

    # The session carries the language to whichever engine it loads.
    from voicepad import session as session_mod
    import inspect
    signature = inspect.signature(session_mod.Session.__init__)
    check("the session defaults to no language", signature.parameters["language"].default == "",
          str(signature.parameters["language"].default))
finally:
    for name, value in original.items():
        setattr(recognizer, name, value)

print("language test passed")
