"""The dictionary gate: off by default, on only with `dictionaryEnabled`.

A dictionary.txt with rules on disk must not touch a transcript — live engine,
final pass or `--feed` — until the setting opts in; then the rules apply again.
The setting is read from a temp XDG_DATA_HOME's voicepad folder (never
VOICEPAD_DATA, which breaks models_test isolation), with the installed models
symlinked in.

    python linux/tests/dictionary_gate_test.py
"""

import json
import os
import shutil
import subprocess
import sys
import tempfile
import types
from pathlib import Path

import numpy as np

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

import sherpa_onnx  # noqa: E402

from voicepad import SAMPLE_RATE, dictionary, engine, models, paths  # noqa: E402
from voicepad import session as session_mod  # noqa: E402
from voicepad.notes import NoteStore  # noqa: E402
from voicepad.settings import Settings  # noqa: E402

FIXTURES = REPO / "web" / "dev-fixtures"


def check(name: str, ok: bool, detail: str = ""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail and not ok else ""))
    if not ok:
        sys.exit(1)


def skip(name: str, why: str):
    print(f"skip {name}  — {why}")


root = Path(tempfile.mkdtemp(prefix="vp-dict-gate-"))
xdg = root / "xdg"
data = xdg / "voicepad"
data.mkdir(parents=True)
saved_env = {k: os.environ.get(k) for k in ("XDG_DATA_HOME", "VOICEPAD_DATA")}
os.environ["XDG_DATA_HOME"] = str(xdg)
os.environ.pop("VOICEPAD_DATA", None)
dictionary.use_base(None)
dictionary.set_enabled(False)
dictionary._cache = None

# The setting itself: off until explicitly turned on, and written under the
# settings.json key `dictionaryEnabled`.
dictionary.path().write_text("voice pad => VoicePad\nnightfall => Nightfall\n")
dictionary._cache = None
check("the setting is off by default", Settings(base=data).dictionary_enabled is False)
settings = Settings(base=data)
settings.dictionary_enabled = True
check("turning it on writes dictionaryEnabled",
      json.loads((data / "settings.json").read_text()).get("dictionaryEnabled") is True)
check("and reads back on", Settings(base=data).dictionary_enabled is True)
settings.dictionary_enabled = False
check("turning it off writes false too",
      json.loads((data / "settings.json").read_text()).get("dictionaryEnabled") is False)

# The setting reaches the one gate through Session, defaulting off.
vad = paths.bundled_vad()


class Offline(session_mod.Session):
    def _load_engine(self, choice):
        self._engine, self._engine_choice = None, choice


if vad is None:
    skip("the session dictionary gate", "no Silero VAD on this machine (would need a download)")
else:
    Offline(NoteStore(base=data), models.DEFAULT, str(vad))
    check("a default session keeps the dictionary off", not dictionary.enabled())
    Offline(NoteStore(base=data), models.DEFAULT, str(vad), dictionary_enabled=True)
    check("the setting reaches the session's gate", dictionary.enabled())
    Offline(NoteStore(base=data), models.DEFAULT, str(vad), dictionary_enabled=False)
    check("and off goes back off", not dictionary.enabled())

# Engine-level checks with a stand-in recogniser so no model is loaded.
fake = root / "model"
fake.mkdir()
for name in ("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx"):
    (fake / name).write_bytes(b"not a model")
(fake / "tokens.txt").write_text("a 0\n")


def fake_recognizer(text):
    class Rec:
        def create_stream(self):
            return types.SimpleNamespace(
                accept_waveform=lambda rate, samples: None,
                decode_stream=lambda stream: None,
                result=types.SimpleNamespace(text=text, lang="en"),
            )

        def decode_stream(self, stream):
            pass

    return Rec()


recognizer = sherpa_onnx.OfflineRecognizer
originals = {name: getattr(recognizer, name) for name in ("from_transducer", "from_qwen3_asr")}
recognizer.from_transducer = lambda *a, **k: fake_recognizer("open voice pad now")
recognizer.from_qwen3_asr = lambda *a, **k: fake_recognizer("<|en|><asr_text>open voice pad now")
try:
    samples = np.zeros(SAMPLE_RATE, np.float32)
    live = engine.SherpaEngine(models.DEFAULT, fake, "en")
    polish = engine.Qwen3FinalPass(fake)

    dictionary.set_enabled(False)
    check("off: the live engine leaves a dictionary word alone",
          live.transcribe(samples).text == "open voice pad now",
          live.transcribe(samples).text)
    check("off: the final pass leaves a dictionary word alone",
          polish.transcribe(samples).text == "open voice pad now",
          polish.transcribe(samples).text)

    dictionary.set_enabled(True)
    check("on: the live engine applies the rule",
          live.transcribe(samples).text == "open VoicePad now",
          live.transcribe(samples).text)
    check("on: the final pass applies the rule",
          polish.transcribe(samples).text == "open VoicePad now",
          polish.transcribe(samples).text)
finally:
    for name, value in originals.items():
        setattr(recognizer, name, value)

# `--feed` end to end: the same gate through main(), reading settings.json.
live_models = None
for candidate in (os.environ.get("VOICEPAD_LIVE_MODELS"),
                  Path.home() / "Library" / "Application Support" / "voicepad-cli" / "models",
                  Path.home() / ".local" / "share" / "voicepad" / "models"):
    if candidate and (Path(candidate) / models.DEFAULT.archive / ".complete").exists():
        live_models = Path(candidate)
        break

if live_models is None:
    skip("--feed with the dictionary off/on", "no installed live model to symlink")
elif not (FIXTURES / "speech.wav").exists():
    skip("--feed with the dictionary off/on", f"no {FIXTURES / 'speech.wav'}")
else:
    models_link = data / "models"
    if models_link.is_dir() and not models_link.is_symlink():
        if not any(models_link.iterdir()):
            models_link.rmdir()
        else:
            shutil.rmtree(models_link)
    if not models_link.exists():
        models_link.symlink_to(live_models)
    dictionary.path().write_text("nightfall => Nightfall\n")
    dictionary._cache = None
    feed_settings = data / "settings.json"
    if feed_settings.exists():
        feed_settings.unlink()

    def run_feed():
        env = dict(os.environ)
        env["XDG_DATA_HOME"] = str(xdg)
        env.pop("VOICEPAD_DATA", None)
        previous = env.get("PYTHONPATH", "")
        env["PYTHONPATH"] = str(REPO / "linux") + (os.pathsep + previous if previous else "")
        proc = subprocess.run(
            [sys.executable, "-m", "voicepad.main", "--feed",
             str(FIXTURES / "speech.wav")],
            cwd=str(REPO / "linux"), env=env, capture_output=True, text=True, timeout=240)
        return proc

    def feed_text(proc):
        note = json.loads(proc.stdout)
        if isinstance(note, list):
            note = note[-1]
        revisions = note.get("revisions") or []
        return revisions[-1].get("text", "") if revisions else ""

    proc = run_feed()
    check("--feed exits cleanly with the dictionary off", proc.returncode == 0, proc.stderr[-400:])
    text = feed_text(proc)
    check("off: --feed does not apply the dictionary rule",
          "early nightfall" in text and "Nightfall" not in text, text)

    Settings(base=data).dictionary_enabled = True
    proc = run_feed()
    check("--feed exits cleanly with the dictionary on", proc.returncode == 0, proc.stderr[-400:])
    text = feed_text(proc)
    check("on: --feed applies the dictionary rule",
          "early Nightfall" in text, text)

for key, value in saved_env.items():
    if value is None:
        os.environ.pop(key, None)
    else:
        os.environ[key] = value

print("dictionary gate test passed")
