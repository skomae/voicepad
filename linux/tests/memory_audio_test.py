"""Phase A: a note's audio lives in memory, and never in `recordings/`.

    python linux/tests/memory_audio_test.py

No microphone and no model download: the session runs with a stand-in engine
and a WAV from the fixtures, exactly like `--feed`.
"""

import sys
import tempfile
from pathlib import Path

import numpy as np

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad import SAMPLE_RATE, models, paths  # noqa: E402
from voicepad.chunks import UTTERANCES  # noqa: E402
from voicepad.engine import Transcript  # noqa: E402
from voicepad.notes import (  # noqa: E402
    DONE, FAILED, IN_PROGRESS, PENDING, RECORDING,
    MEMORY_CAP, MemoryAudio, NoteStore, WavWriter, current_text, new_note,
)
from voicepad.session import Session  # noqa: E402

FIXTURES = REPO / "web" / "dev-fixtures"
EXPECTED = "After early nightfall the yellow lamps would light up here and there the squalid quarter of the brothels."


def check(name: str, ok: bool, detail: str = ""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail and not ok else ""))
    if not ok:
        sys.exit(1)


def skip(name: str, why: str):
    print(f"skip {name}  — {why}")


# --- MemoryAudio itself -------------------------------------------------------

a = MemoryAudio()
check("nothing written is zero samples", a.samples == 0 and a.array().size == 0)
check("nothing written is not truncated", a.truncated is False)

blocks = [np.full(100, 0.5, np.float32), np.full(50, -0.25, np.float32), np.zeros(0, np.float32)]
for block in blocks:
    a.write(block)
joined = np.concatenate(blocks)
check("write counts samples", a.samples == 150, str(a.samples))
check("array() is the blocks in order, exactly",
      a.array().size == 150 and np.array_equal(a.array(), joined))
check("array() is float32", a.array().dtype == np.float32, str(a.array().dtype))
check("close() is a no-op", (a.close() or True) and a.samples == 150)

# The microphone reuses its buffer: a write must copy, not alias.
buf = np.zeros(10, np.float32)
a2 = MemoryAudio()
a2.write(buf)
buf[:] = 1.0
check("a written block is copied, not aliased", float(a2.array().sum()) == 0.0)

# The cap: past it, audio stops accumulating, nothing raises, the tail is kept.
small = MemoryAudio(cap=1000)
small.write(np.ones(700, np.float32))
check("under the cap, nothing is truncated", not small.truncated and small.samples == 700)
small.write(np.ones(500, np.float32))
check("the cap is never exceeded", small.samples == 1000, str(small.samples))
check("cutting a block short is still a truncation", small.truncated is True)
small.write(np.ones(64, np.float32))
check("writing past a full buffer is harmless", small.samples == 1000 and small.truncated)
check("the kept audio is what fitted, unchanged",
      np.array_equal(small.array(), np.ones(1000, np.float32)))
check("the default cap is 30 minutes", MEMORY_CAP == 30 * 60 * SAMPLE_RATE, str(MEMORY_CAP))
check("a default MemoryAudio reports that cap", MemoryAudio().cap == MEMORY_CAP)

# --- new_note / recover -------------------------------------------------------

note = new_note()
check("a new note keeps the schema key", "audioFileName" in note)
check("a new note names no audio file", note["audioFileName"] is None, str(note["audioFileName"]))
check("a new note starts RECORDING", note["status"] == RECORDING)

with tempfile.TemporaryDirectory() as tmp:
    store = NoteStore(base=Path(tmp))
    from voicepad.notes import now_ms
    base = now_ms()
    # A crash mid-recording: audio was in memory, only the live words survive.
    store.add({"id": "crashed", "createdAt": base, "status": RECORDING, "audioFileName": None,
               "partialText": "half a sentence", "revisions": [], "attempts": 0})
    # A crash before a word was said: nothing to keep.
    store.add({"id": "empty-crash", "createdAt": base + 1, "status": RECORDING,
               "audioFileName": None, "partialText": None, "revisions": [], "attempts": 0})
    # An interrupted whole-note transcription with no file: not recoverable.
    store.add({"id": "no-file-pending", "createdAt": base + 2, "status": IN_PROGRESS,
               "audioFileName": None, "partialText": "kept words", "revisions": [], "attempts": 1})

    # A note from an older build, with its WAV still on disk.
    legacy_wav = store.recordings / "legacy.wav"
    w = WavWriter(legacy_wav)
    w.write(np.zeros(SAMPLE_RATE, np.float32))
    w.close()
    store.add({"id": "legacy", "createdAt": base + 3, "status": RECORDING,
               "audioFileName": "legacy.wav", "partialText": None, "revisions": [], "attempts": 0})
    # A saved note with neither audio nor text (a bad import): dropped.
    store.add({"id": "ghost", "createdAt": base + 4, "status": PENDING,
               "audioFileName": None, "partialText": None, "revisions": [], "attempts": 0})

    todo = store.recover_after_restart()
    notes = {n["id"]: n for n in NoteStore(base=Path(tmp)).all()}
    check("a crashed note with words is kept as DONE",
          notes.get("crashed", {}).get("status") == DONE, str(notes.get("crashed")))
    check("its words are still there", notes["crashed"].get("partialText") == "half a sentence")
    check("a crashed note with no words is dropped", "empty-crash" not in notes)
    check("an interrupted whole-note pass keeps its words", "no-file-pending" in notes and
          notes["no-file-pending"]["status"] == DONE, str(notes.get("no-file-pending")))
    check("a note with a file is queued for transcription", "legacy" in todo, str(todo))
    check("a note with no file is never queued", set(todo) <= {"legacy"}, str(todo))
    check("a note with neither words nor audio is dropped", "ghost" not in notes)
    check("the recovery settled the legacy note to PENDING",
          notes["legacy"]["status"] == PENDING, str(notes["legacy"]["status"]))

# --- a whole Session pass writes no audio -------------------------------------

VAD = paths.bundled_vad()


class FakeEngine:
    """A stand-in for a speech model: fixed text, no model file, no download."""

    grouping = UTTERANCES

    def __init__(self, text=EXPECTED, fail_first=0):
        self.text = text
        self.fail_first = fail_first
        self.calls = 0
        self.delivered = False

    def transcribe(self, samples, language_hint=None, preview=False):
        self.calls += 1
        if self.calls <= self.fail_first:
            raise RuntimeError("the model fell over")
        if self.delivered:
            return Transcript("", None, "Fake engine")
        self.delivered = True
        return Transcript(self.text, "en", "Fake engine")


def session_with(engine, store):
    """A Session whose model is a stand-in, loaded on its own worker."""

    class Offline(Session):
        def _load_engine(self, choice):
            self._engine, self._engine_choice = engine, choice

    return Offline(store, models.DEFAULT, str(VAD))


def feed_wav(session, path):
    """Records a WAV through the session the way the microphone would."""
    from voicepad.notes import read_wav
    samples = read_wav(path)
    session.start()
    block = SAMPLE_RATE // 10
    for at in range(0, samples.size, block):
        session.feed(np.ascontiguousarray(samples[at: at + block]))
    return samples


if VAD is None:
    skip("a full session pass", "no Silero VAD on this machine (would need a download)")
else:
    with tempfile.TemporaryDirectory() as tmp:
        data = Path(tmp)
        store = NoteStore(base=data)
        session = session_with(FakeEngine(), store)
        fed = feed_wav(session, FIXTURES / "speech.wav")
        session.stop()
        session.wait_idle()
        notes = store.all()
        check("the pass made exactly one note", len(notes) == 1, str(len(notes)))
        one = notes[0]
        check("the note has the transcript", current_text(one) == EXPECTED, current_text(one)[:60])
        check("the transcript is a TRANSCRIPTION revision",
              one["revisions"][0]["source"] == "TRANSCRIPTION", str(one["revisions"][0]["source"]))
        check("the note is DONE", one["status"] == DONE, str(one["status"]))
        check("the note names no audio file", one.get("audioFileName") is None,
              str(one.get("audioFileName")))
        check("its duration is the audio it heard",
              abs(one["durationSeconds"] - fed.size / SAMPLE_RATE) < 0.2,
              str(one["durationSeconds"]))
        stray = sorted(p.name for p in data.rglob("*.wav"))
        check("no WAV exists anywhere under the data dir", not stray, str(stray))
        check("recordings/ is empty", not list(store.recordings.iterdir()),
              str([p.name for p in store.recordings.iterdir()]))
        check("no text was kept as a partial", one.get("partialText") is None)

    # The live pass failed: the clip is transcribed again from memory instead of
    # from a file (there is none).
    with tempfile.TemporaryDirectory() as tmp:
        data = Path(tmp)
        store = NoteStore(base=data)
        engine = FakeEngine(fail_first=1)     # every live commit raises
        session = session_with(engine, store)
        feed_wav(session, FIXTURES / "speech.wav")
        session.stop()
        session.wait_idle()
        notes = store.all()
        check("a failed live pass still leaves one note", len(notes) == 1, str(len(notes)))
        check("the note has its text from the in-memory retry",
              current_text(notes[0]) == EXPECTED, current_text(notes[0])[:60])
        check("the retry is a TRANSCRIPTION revision",
              notes[0]["revisions"][0]["source"] == "TRANSCRIPTION",
              str([r["source"] for r in notes[0]["revisions"]]))
        check("the retry read the whole clip from memory", engine.calls >= 2, str(engine.calls))
        check("the retry wrote no file", not list(store.recordings.iterdir()))

print("memory audio test passed")
