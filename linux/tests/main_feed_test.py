"""--feed exit paths: bounded post-stop wait and no-speech [] output.

    python linux/tests/main_feed_test.py

Uses fake Session/store/WAV input: no model, no microphone, no data-dir writes.
"""

import contextlib
import io
import json
import sys
import tempfile
from pathlib import Path

import numpy as np

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad import main, models, notes, session as session_mod  # noqa: E402
from voicepad.session import Listener  # noqa: E402


def check(name: str, ok: bool, detail: str = ""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail and not ok else ""))
    if not ok:
        sys.exit(1)


class FakeStore:
    notes: dict = {}
    instances: list = []

    def __init__(self, *a, **kw):
        self.closed = False
        FakeStore.instances.append(self)

    def get(self, nid):
        return self.notes.get(nid)

    def close(self):
        self.closed = True


class FakeSession:
    wait_results: list = []
    instances: list = []

    def __init__(self, store, choice, vad, listener, language="", dictionary_enabled=False,
                 audio_prefilter=True):
        self.store = store
        self.listener = listener
        self.audio_prefilter = audio_prefilter
        self.waits = []
        self.results = list(FakeSession.wait_results)
        self.auto_split = None
        self.note_id = "n1"
        FakeSession.instances.append(self)

    def set_separate_speakers(self, on):
        pass

    def wait_idle(self, polish=True, timeout=None):
        self.waits.append(timeout)
        return self.results.pop(0) if self.results else True

    def start(self):
        return self.note_id

    def feed(self, samples):
        pass

    def preview_tick(self):
        pass

    def split(self):
        return self.note_id

    def stop(self):
        pass


def run_feed(store_notes: dict, wait_results: list, **kwargs):
    FakeStore.notes = store_notes
    FakeStore.instances.clear()
    FakeSession.wait_results = wait_results
    FakeSession.instances.clear()
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        rc = main.feed("dummy.wav", "PARAKEET_V3", [], "OFF", **kwargs)
    return rc, out.getvalue(), err.getvalue(), list(FakeSession.instances), list(FakeStore.instances)


orig = (notes.NoteStore, notes.read_wav, session_mod.Session, models.ensure_vad)
try:
    notes.NoteStore = FakeStore
    notes.read_wav = lambda path: np.zeros(1000, dtype=np.float32)
    session_mod.Session = FakeSession
    models.ensure_vad = lambda: Path("dummy-vad.onnx")

    # No speech found: the empty note was dropped; print [] and fail rc.
    rc, out, err, sessions, stores = run_feed({}, [True, True])
    check("no-speech --feed prints [] and returns nonzero",
          rc == 1 and out.strip() == "[]" and json.loads(out) == [],
          f"rc={rc} stdout={out.strip()!r}")
    check("--feed waits unbounded before the clock and 30 s after stop",
          sessions and sessions[0].waits == [None, 30], str(sessions[0].waits if sessions else None))
    check("the store is closed on the no-speech path", stores and stores[0].closed)

    # A wedged transcription after stop: bounded wait prints an error, rc != 0.
    note = {"id": "n1", "status": "DONE", "revisions": [{"text": "hi"}]}
    rc, out, err, sessions, stores = run_feed({"n1": note}, [True, False])
    check("a post-stop timeout returns nonzero instead of hanging", rc == 1, f"rc={rc}")
    check("the post-stop timeout prints an error line",
          "did not finish within 30 s" in err, err.strip())
    check("the post-stop wait is bounded to 30 s",
          sessions and sessions[0].waits == [None, 30], str(sessions[0].waits if sessions else None))
    check("no note JSON is printed on timeout", out.strip() == "", out.strip()[:60])
    check("the store is closed on the timeout path", stores and stores[0].closed)

    # Still works normally when a note has text.
    rc, out, err, sessions, stores = run_feed({"n1": note}, [True, True])
    check("a successful --feed still prints the note and returns 0",
          rc == 0 and json.loads(out)["id"] == "n1", f"rc={rc} stdout={out.strip()[:60]}")
    check("--feed defaults the prefilter to on",
          bool(sessions) and sessions[0].audio_prefilter is True,
          str(sessions[0].audio_prefilter if sessions else None))
    rc, out, err, sessions, stores = run_feed({"n1": note}, [True, True], audio_prefilter=False)
    check("--feed passes audioPrefilter=false through to the Session",
          rc == 0 and bool(sessions) and sessions[0].audio_prefilter is False,
          str(sessions[0].audio_prefilter if sessions else None))
finally:
    notes.NoteStore, notes.read_wav, session_mod.Session, models.ensure_vad = orig

print("main feed test passed")
