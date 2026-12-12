"""Phase B: the final pass — the guards, the model, and a note polished end to end.

    python linux/tests/final_pass_test.py                 # guards only
    VOICEPAD_QWEN3_DIR=~/.hermes/cache/scratch/qwenasr/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25 \
      python linux/tests/final_pass_test.py               # and the real model

The real-model tests SKIP unless VOICEPAD_QWEN3_DIR points at an installed
model, so nothing here ever downloads one: the only download path is the
settings action (`S`, then `d`) in the app.
"""

import asyncio
import os
import sys
import tempfile
import time
from pathlib import Path

import numpy as np

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad import SAMPLE_RATE, models, paths  # noqa: E402
from voicepad.chunks import UTTERANCES  # noqa: E402
from voicepad.engine import FINAL_PASS_ENGINE, Qwen3FinalPass, Transcript, split_language  # noqa: E402
from voicepad.notes import DONE, NoteStore, current_text  # noqa: E402
from voicepad.session import Session  # noqa: E402
from voicepad.settings import Settings  # noqa: E402
from voicepad.text import polished_text_or_none, word_count  # noqa: E402

FIXTURES = REPO / "web" / "dev-fixtures"
MODEL_DIR = os.environ.get("VOICEPAD_QWEN3_DIR", "").strip()
WAV_DIR = Path(os.environ.get("VOICEPAD_TEST_WAVS") or
               (Path(MODEL_DIR).expanduser().parent if MODEL_DIR else ""))


def check(name: str, ok: bool, detail: str = ""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail and not ok else ""))
    if not ok:
        sys.exit(1)


def skip(name: str, why: str):
    print(f"skip {name}  — {why}")


# --- the guard: pure ----------------------------------------------------------

check("“买牛奶” is three words", word_count("买牛奶") == 3, str(word_count("买牛奶")))
check("“Buy milk” is two words", word_count("Buy milk") == 2, str(word_count("Buy milk")))
check("an empty text is no words", word_count("") == 0 and word_count(None) == 0)
check("punctuation is not a word", word_count("  hello, world!  ") == 2,
      str(word_count("  hello, world!  ")))
check("Han keeps its punctuation out of the count", word_count("买牛奶。") == 3,
      str(word_count("买牛奶。")) )
check("kana counts per character", word_count("こんにちは") == 5, str(word_count("こんにちは")))
check("a mixed token counts both", word_count("我的iPhone") == 3, str(word_count("我的iPhone")))
check("a Japanese sentence counts its characters",
      word_count("これは ぺんです") == 7, str(word_count("これは ぺんです")))

LIVE = "the quick brown fox jumps over the lazy dog and then keeps running"
# Empty: the model heard nothing.
check("an empty final keeps the live text", polished_text_or_none(LIVE, "") is None)
check("a blank final keeps the live text", polished_text_or_none(LIVE, "   \n") is None)
# Fewer than half the live words: the model lost the note.
check("a far shorter final keeps the live text",
      polished_text_or_none("one two three four five six seven eight", "one two") is None,
      str(word_count("one two")))
check("exactly half is not a rejection",
      polished_text_or_none("one two three four", "one two") == "one two")
# More than twice the live length plus two: the model looped or invented words.
check("a far longer final keeps the live text",
      polished_text_or_none("one two", "one two three four five six seven") is None,
      str(word_count("one two three four five six seven")))
check("twice plus two is the edge",
      polished_text_or_none("one two", "one two three four five six") == "one two three four five six")
# A normal correction is kept, trimmed.
check("a reasonable final is taken", polished_text_or_none(LIVE, "  A quick brown fox jumps over a lazy dog, then keeps running.  ")
      == "A quick brown fox jumps over a lazy dog, then keeps running.")
check("Chinese is guarded by characters too",
      polished_text_or_none("买牛奶", "买 牛 奶") is not None)
check("a Chinese final that lost most of the note is dropped",
      polished_text_or_none("一二三四五六七八", "一二") is None)

# The model's own output format: `<|zh|><asr_text>…`.
language, text = split_language("<|zh|><asr_text>买牛奶")
check("a language marker is read", language == "zh" and text == "买牛奶", f"{language} {text!r}")
language, text = split_language("<|en|><asr_text>Buy milk")
check("an English marker is read", language == "en" and text == "Buy milk", f"{language} {text!r}")
language, text = split_language("Buy milk")
check("a plain answer has no language", language is None and text == "Buy milk", f"{language} {text!r}")
language, text = split_language("Buy milk", "en")
check("the model's reported language is used", language == "en" and text == "Buy milk")
check("the marker is not part of the note",
      split_language("<|ja|><asr_text>こんにちは")[1] == "こんにちは")


class FakeLiveEngine:
    """A stand-in for the live model, so only the final pass uses a real one."""

    grouping = UTTERANCES

    def __init__(self, text):
        self.text = text
        self.delivered = False

    def transcribe(self, samples, language_hint=None, preview=False):
        if self.delivered:
            return Transcript("", None, "Fake")
        self.delivered = True
        return Transcript(self.text, "en", "Fake")


def session_with_live(text, store, final_pass=True):
    class Offline(Session):
        def _load_engine(self, choice):
            self._engine, self._engine_choice = FakeLiveEngine(text), choice

    return Offline(store, models.DEFAULT, str(paths.bundled_vad()), final_pass=final_pass)


def feed_wav(session, path):
    from voicepad.notes import read_wav
    samples = read_wav(path)
    session.start()
    block = SAMPLE_RATE // 10
    for at in range(0, samples.size, block):
        session.feed(np.ascontiguousarray(samples[at: at + block]))
    return samples


# --- the real model (skipped without VOICEPAD_QWEN3_DIR) ----------------------

# A plausible, longer-than-half live transcription of en_m.wav: the guard wants
# the final pass to be a correction, not a summary.
LIVE_EN_M = ("So the plan for the release is that we freeze the branch on Thursday, run the full "
             "test suite on Friday morning and then ship on Monday. I still need to update the "
             "change log and the version code and check whether the Linux packaging needs a bump "
             "because the formula pins a tarball at a commit")
EN_S, EN_M = WAV_DIR / "en_s.wav", WAV_DIR / "en_m.wav"


def model_ready() -> bool:
    return bool(MODEL_DIR) and models.final_pass_installed()


if not model_ready():
    skip("a real Qwen3-ASR transcription", "VOICEPAD_QWEN3_DIR is not set (no download in tests)")
    skip("a FINAL_PASS revision on a real note", "VOICEPAD_QWEN3_DIR is not set")
    skip("the end-to-end polished note", "VOICEPAD_QWEN3_DIR is not set")
else:
    check("the final pass model is found", models.final_pass_installed(),
          str(models.final_pass_dir()))
    check("it is not offered as a live engine", models.FINAL_PASS not in models.CHOICES
          and all(c.key != "QWEN3_ASR" for c in models.CHOICES))
    check("it says how big it is", models.FINAL_PASS.size_mb == 937, str(models.FINAL_PASS.size_mb))

    if not EN_S.exists():
        skip("a real Qwen3-ASR transcription", f"no test WAVs in {WAV_DIR}")
    else:
        engine = Qwen3FinalPass(models.final_pass_dir())
        from voicepad.notes import read_wav
        t = engine.transcribe(read_wav(EN_S))
        check("the model transcribes English", "dentist" in t.text.lower(), t.text[:120])
        check("the transcript is not empty", word_count(t.text) >= 10, str(word_count(t.text)))
        check("the revision names the final-pass engine", t.engine == FINAL_PASS_ENGINE, str(t.engine))
        check("a too-short clip is refused", engine.transcribe(np.zeros(100, np.float32)).text == "")

    if not EN_M.exists():
        skip("a FINAL_PASS revision on a real note", f"no {EN_M}")
    else:
        check("the live stand-in is long enough for the guard",
              polished_text_or_none(LIVE_EN_M, "x " * 40) is not None)

        def polish_once(final_pass=True) -> tuple[float, dict]:
            """Records en_m through a session, waits for the polish, returns (s, note)."""
            data = Path(tempfile.mkdtemp(prefix="vp-polish-"))
            store = NoteStore(base=data)
            session = session_with_live(LIVE_EN_M, store, final_pass=final_pass)
            feed_wav(session, EN_M)
            session.stop()
            session.wait_idle(polish=False)
            note_id = store.all()[0]["id"]
            started = time.monotonic()
            while time.monotonic() - started < 180:
                note = store.get(note_id) or {}
                revs = note.get("revisions") or []
                if len(revs) > 1:
                    return time.monotonic() - started, note
                time.sleep(0.05)
            return time.monotonic() - started, store.get(note_id) or {}

        cold, note = polish_once()
        revisions = note.get("revisions") or []
        check("the polished note has two revisions", len(revisions) == 2, str(len(revisions)))
        check("the second is the final pass",
              revisions and revisions[-1].get("source") == "FINAL_PASS",
              str([r.get("source") for r in revisions]))
        check("the final pass names its model",
              revisions and revisions[-1].get("engine") == FINAL_PASS_ENGINE,
              str(revisions[-1].get("engine") if revisions else ""))
        check("the live text is still there", revisions and revisions[0].get("source") == "TRANSCRIPTION")
        final_text = revisions[-1]["text"] if revisions else ""
        check("the polished text is longer than the stand-in",
              word_count(final_text) > word_count(LIVE_EN_M),
              f"{word_count(final_text)} vs {word_count(LIVE_EN_M)}")
        check("the polished text says something", word_count(final_text) >= 10, str(word_count(final_text)))
        check("the note stays DONE", note.get("status") == DONE, str(note.get("status")))
        print(f"     cool polish (model load + 15.8 s clip): {cold:.2f} s")

        warm, note2 = polish_once()
        check("the second note is polished too",
              len(note2.get("revisions") or []) == 2,
              str([r.get("source") for r in note2.get("revisions") or []]))
        print(f"     warm polish (15.8 s clip, model already loaded): {warm:.2f} s")

        # Off means off: no second revision, nothing loaded.
        took, note3 = polish_once(final_pass=False)
        check("with the final pass off nothing is polished",
              len(note3.get("revisions") or []) == 1,
              str([r.get("source") for r in note3.get("revisions") or []]))

        # --- end to end: the terminal app, a WAV standing in for the mic ----
        async def end_to_end():
            from textual.widgets import Static

            from voicepad.tui import VoicepadApp

            live_models = os.environ.get("VOICEPAD_LIVE_MODELS") or str(
                Path.home() / "Library" / "Application Support" / "voicepad-cli" / "models")
            if not (Path(live_models) / models.DEFAULT.archive / ".complete").exists():
                skip("the end-to-end polished note", f"no live model installed in {live_models}")
                return
            data = Path(tempfile.mkdtemp(prefix="vp-e2e-polish-"))
            (data / "models").symlink_to(live_models)
            os.environ["VOICEPAD_DATA"] = str(data)
            os.environ["VOICEPAD_MIC_FILE"] = str(EN_M)
            Settings(base=data).final_pass = True   # the setting the session reads at start
            app = VoicepadApp(record=True, data_dir=data)
            started = time.monotonic()
            first_text_at = None
            polished_at = None
            seen_polished = False
            try:
                async with app.run_test(size=(120, 36)) as pilot:
                    while time.monotonic() - started < 240:
                        notes = NoteStore(base=data).all()
                        revs = (notes[0].get("revisions") or []) if notes else []
                        if first_text_at is None and revs:
                            first_text_at = time.monotonic()
                        if revs and revs[-1].get("source") == "FINAL_PASS":
                            polished_at = time.monotonic()
                            break
                        if "Polished" in str(app.query_one("#status", Static).content):
                            seen_polished = True
                        await pilot.pause(0.1)
                    # The "Polished" line paints on the next tick and clears itself.
                    for _ in range(40):
                        if "Polished" in str(app.query_one("#status", Static).content):
                            seen_polished = True
                            break
                        await pilot.pause(0.1)
                    notes = NoteStore(base=data).all()
                    revs = (notes[0].get("revisions") or []) if notes else []
                    check("the note has two revisions", len(revs) == 2,
                          str([r.get("source") for r in revs]))
                    check("the second is FINAL_PASS",
                          revs and revs[-1].get("source") == "FINAL_PASS",
                          str([r.get("source") for r in revs]))
                    check("the polished note kept its live words",
                          revs and revs[0].get("source") == "TRANSCRIPTION")
                    check("the note names no audio file",
                          notes and notes[0].get("audioFileName") is None,
                          str(notes[0].get("audioFileName") if notes else ""))
                    check("recordings/ is still empty", not list((data / "recordings").iterdir()),
                          str([p.name for p in (data / "recordings").iterdir()]))
                    check("no WAV anywhere in the data dir", not list(data.rglob("*.wav")),
                          str([p.name for p in data.rglob("*.wav")]))
                    check("the status line said Polished", seen_polished)
                    if first_text_at and polished_at:
                        print(f"     end-to-end polish (note DONE -> FINAL_PASS): "
                              f"{polished_at - first_text_at:.2f} s")
            finally:
                os.environ.pop("VOICEPAD_MIC_FILE", None)
                os.environ.pop("VOICEPAD_DATA", None)

        asyncio.run(end_to_end())

print("final pass test passed")
