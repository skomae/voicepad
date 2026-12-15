"""Robustness of the core recording pipeline: worker liveness, recovery,
drop accounting, non-blocking control path, polish deferral/containment,
pre-VAD normalization and commit pre-roll.

    python linux/tests/session_robustness_test.py

Uses the bundled Silero VAD and a stand-in engine (no model download, no mic).
"""

import contextlib
import io
import os
import sys
import tempfile
import threading
import time
from pathlib import Path

import numpy as np

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad import SAMPLE_RATE, engine as enginemod, models, paths  # noqa: E402
from voicepad.chunks import Span, UTTERANCES  # noqa: E402
from voicepad.detector import SpeechDetector  # noqa: E402
from voicepad.engine import Transcript, final_pass_threads  # noqa: E402
from voicepad.notes import (  # noqa: E402
    DONE, FAILED, IN_PROGRESS, PENDING, NoteStore, WavWriter, current_text, read_wav,
)
from voicepad.session import (  # noqa: E402
    AudioNormalizer, COMMIT_PREROLL, COMMIT_PREROLL_SAMPLES, Listener,
    PAD, Session, _MAX_CONTROL_JOBS, _MAX_CONTROL_OVERFLOW, _MAX_JOBS,
)

FIXTURES = REPO / "web" / "dev-fixtures"
EXPECTED = ("After early nightfall the yellow lamps would light up here and there "
            "the squalid quarter of the brothels.")
VAD = paths.bundled_vad()


def check(name: str, ok: bool, detail: str = ""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail and not ok else ""))
    if not ok:
        sys.exit(1)


def skip(name: str, why: str):
    print(f"skip {name}  — {why}")


def rms(x: np.ndarray) -> float:
    x = np.asarray(x, dtype=np.float64)
    return float(np.sqrt(np.mean(x * x))) if x.size else 0.0


class LiveEngine:
    """Stand-in live model: records what it was asked to transcribe."""

    grouping = UTTERANCES

    def __init__(self, text=EXPECTED, fail_times=0):
        self.text = text
        self.fail_times = fail_times
        self.calls = 0
        self.received: list[np.ndarray] = []

    def transcribe(self, samples, language_hint=None, preview=False):
        if preview:
            return Transcript("", None, "Fake")
        self.calls += 1
        self.received.append(np.asarray(samples).copy())
        if self.calls <= self.fail_times:
            raise RuntimeError("the model fell over")
        return Transcript(self.text, "en", "Fake")


class EmptyRecoveryEngine(LiveEngine):
    """First (live) call fails; the recovery pass returns empty text."""

    def transcribe(self, samples, language_hint=None, preview=False):
        if preview:
            return Transcript("", None, "Fake")
        self.calls += 1
        self.received.append(np.asarray(samples).copy())
        if self.calls == 1:
            raise RuntimeError("live pass failed")
        return Transcript("", None, "Fake")


class CaptureEngine(LiveEngine):
    """Transcribes only if the audio was normalised to a usable level."""

    def __init__(self, min_rms=0.03, text=EXPECTED):
        super().__init__(text=text)
        self.min_rms = min_rms

    def transcribe(self, samples, language_hint=None, preview=False):
        if preview:
            return Transcript("", None, "Fake")
        self.calls += 1
        self.received.append(np.asarray(samples).copy())
        if rms(samples) < self.min_rms:
            return Transcript("", None, "Fake")
        return Transcript(self.text, "en", "Fake")


class Recorder(Listener):
    def __init__(self):
        self.engine_states: list[tuple[str, float, str]] = []
        self.polish_states: list[tuple[str, str]] = []
        self.segments: list[tuple] = []
        self.finished: list[tuple[str, str]] = []

    def on_engine_state(self, state, progress, message):
        self.engine_states.append((state, progress, message))

    def on_polish_state(self, note_id, state):
        self.polish_states.append((note_id, state))

    def on_segment(self, note_id, text, full_text=None):
        self.segments.append((note_id, text, full_text))

    def on_note_finished(self, note_id, text):
        self.finished.append((note_id, text))


def make_session(store, engine, listener=None, **kwargs):
    class Offline(Session):
        def _load_engine(self, choice):
            self._engine, self._engine_choice = engine, choice

    return Offline(store, models.DEFAULT, str(VAD), listener, **kwargs)


def feed_samples(session, samples, block=SAMPLE_RATE // 10):
    for at in range(0, samples.size, block):
        session.feed(np.ascontiguousarray(samples[at: at + block]))


def feed_wav(session, path):
    samples = read_wav(path)
    session.start()
    feed_samples(session, samples)
    return samples


def blocked_session(store, engine=None, listener=None):
    """A Session whose worker is parked in _load_engine behind a gate."""
    gate = threading.Event()
    entered = threading.Event()

    class Blocked(Session):
        def _load_engine(self, choice):
            entered.set()
            gate.wait(5)
            self._engine, self._engine_choice = engine or LiveEngine(), choice

    session = Blocked(store, models.DEFAULT, str(VAD), listener)
    entered.wait(2)
    return session, gate


if VAD is None:
    skip("session robustness", "no Silero VAD on this machine (would need a download)")
    print("session robustness test passed")
    sys.exit(0)


# ---------------------------------------------------------------------------
# A1: worker liveness (raising store.update) + bounded wait_idle
# ---------------------------------------------------------------------------

class ExplodingStore(NoteStore):
    """Raises from the worker's error-reporting store.update exactly once."""

    def __init__(self, *a, **kw):
        super().__init__(*a, **kw)
        self.explode_error_report = True

    def update(self, nid, **fields):
        if fields.get("lastError") and self.explode_error_report:
            self.explode_error_report = False
            raise RuntimeError("store update exploded while reporting an error")
        return super().update(nid, **fields)


with tempfile.TemporaryDirectory() as tmp:
    store = ExplodingStore(base=Path(tmp))
    engine = LiveEngine(fail_times=1)      # live commit raises once, recovery works
    session = make_session(store, engine)
    feed_wav(session, FIXTURES / "speech.wav")
    session.stop()
    done = session.wait_idle(polish=False, timeout=10)
    check("worker survives a raising store.update in the error path",
          done and session._worker.is_alive(), f"done={done} alive={session._worker.is_alive()}")
    notes = store.all()
    check("the note still finishes after error-reporting raised",
          len(notes) == 1 and notes[0]["status"] == DONE and current_text(notes[0]) == EXPECTED,
          f"{len(notes)} {notes[0].get('status') if notes else ''}")
    check("the recovery pass ran on the same session", engine.calls >= 2, str(engine.calls))


class WedgeSession(Session):
    def __init__(self, *a, **kw):
        self.release = threading.Event()
        super().__init__(*a, **kw)

    def _load_engine(self, choice):
        self._engine, self._engine_choice = LiveEngine(), choice

    def _handle(self, job):
        if job[0] == "wedge":
            self.release.wait(5)
            return
        super()._handle(job)


with tempfile.TemporaryDirectory() as tmp:
    session = WedgeSession(NoteStore(base=Path(tmp)), models.DEFAULT, str(VAD))
    check("wait_idle(timeout) default path waits normally",
          session.wait_idle(polish=False, timeout=5) is True)
    session._jobs.put(("wedge",))
    started = time.monotonic()
    ok = session.wait_idle(polish=False, timeout=0.25)
    elapsed = time.monotonic() - started
    check("wait_idle honours a bounded timeout on a wedged worker",
          ok is False and 0.15 <= elapsed < 1.5, f"ok={ok} elapsed={elapsed:.2f}")
    check("the wedged worker is still alive", session._worker.is_alive())
    session.release.set()
    check("wait_idle complete once the worker is free",
          session.wait_idle(polish=False, timeout=2) is True)


# ---------------------------------------------------------------------------
# A2: recovery symmetry
# ---------------------------------------------------------------------------

with tempfile.TemporaryDirectory() as tmp:
    store = NoteStore(base=Path(tmp))
    engine = EmptyRecoveryEngine()
    session = make_session(store, engine)
    note_id = session.start()
    store.update(note_id, partialText="kept words")
    feed_samples(session, read_wav(FIXTURES / "speech.wav"))
    session.stop()
    session.wait_idle(polish=False, timeout=10)
    note = store.get(note_id)
    check("recovery with empty output keeps partial text as DONE",
          note is not None and note.get("status") == DONE
          and (note.get("partialText") or "").strip() == "kept words",
          str(note.get("status")) if note else "deleted")

with tempfile.TemporaryDirectory() as tmp:
    store = NoteStore(base=Path(tmp))
    session = make_session(store, EmptyRecoveryEngine())
    note_id = session.start()
    feed_samples(session, read_wav(FIXTURES / "speech.wav"))
    session.stop()
    session.wait_idle(polish=False, timeout=10)
    check("recovery with empty output and no text deletes the note",
          store.get(note_id) is None, str(store.get(note_id)))

with tempfile.TemporaryDirectory() as tmp:
    store = NoteStore(base=Path(tmp))
    engine = LiveEngine(fail_times=2)      # live commit and recovery both raise
    session = make_session(store, engine)
    note_id = session.start()
    store.update(note_id, partialText="kept words")
    feed_samples(session, read_wav(FIXTURES / "speech.wav"))
    session.stop()
    session.wait_idle(polish=False, timeout=10)
    note = store.get(note_id)
    check("a recovery exception settles FAILED (not IN_PROGRESS)",
          note is not None and note.get("status") == FAILED,
          str(note.get("status")) if note else "deleted")
    check("a recovery exception preserves partialText",
          note is not None and (note.get("partialText") or "").strip() == "kept words",
          str(note.get("partialText")) if note else "")


# ---------------------------------------------------------------------------
# A3: drop semantics, counter, waiting timestamps, honest behind_seconds
# ---------------------------------------------------------------------------

with tempfile.TemporaryDirectory() as tmp:
    store = NoteStore(base=Path(tmp))
    session, gate = blocked_session(store)
    session.start()
    rec = session._current
    rec.buffer.append(np.ones(2 * SAMPLE_RATE, np.float32) * 0.01)
    now = time.monotonic()
    in_flight = now - 55.0
    base = now - 40.0
    with session._waiting_lock:
        session._waiting.append(in_flight)
    for i in range(_MAX_JOBS):
        ts = base + i * 0.05
        session._jobs.put_nowait(("commit", "dummy-note", np.zeros(1, np.float32), ts))
        with session._waiting_lock:
            session._waiting.append(ts)
    session._commit(rec, Span(SAMPLE_RATE, SAMPLE_RATE + SAMPLE_RATE // 2))
    session._flush_outbox()
    check("dropped_utterances counts the evicted oldest utterance",
          session.dropped_utterances == 1, str(session.dropped_utterances))
    with session._jobs.mutex:
        queued = list(session._jobs.queue)
    queued_ts = [job[3] for job in queued if job[0] == "commit"]
    check("the oldest queued commit was evicted, the newest enqueued",
          queued_ts and queued_ts[0] != base and queued_ts[0] >= base + 0.05 - 1e-9
          and any(job[0] == "commit" and job[1] == rec.note_id for job in queued),
          f"first={queued_ts[0] - base if queued_ts else None}")
    with session._waiting_lock:
        waiting = list(session._waiting)
    check("the dropped job's own timestamp is gone (not popleft drift)",
          all(abs(t - base) > 1e-9 for t in waiting)
          and any(abs(t - in_flight) < 1e-9 for t in waiting),
          "in-flight timestamp lost or dropped timestamp kept")
    check("waiting matches the queued commits plus the in-flight one",
          len(waiting) == len(queued_ts) + 1,
          f"{len(waiting)} vs {len(queued_ts)} + 1")
    behind = session.behind_seconds()
    check("behind_seconds reflects the oldest unfinished speech",
          54 <= behind <= 56, str(behind))
    gate.set()
    session.stop()
    session.wait_idle(polish=False, timeout=10)

with tempfile.TemporaryDirectory() as tmp:
    store = NoteStore(base=Path(tmp))
    session, gate = blocked_session(store)
    session.start()
    rec = session._current
    rec.buffer.append(np.ones(2 * SAMPLE_RATE, np.float32) * 0.01)
    now = time.monotonic()
    base = now - 25.0
    for i in range(_MAX_JOBS):
        ts = base + i * 0.05
        session._jobs.put_nowait(("commit", "dummy-note", np.zeros(1, np.float32), ts))
        with session._waiting_lock:
            session._waiting.append(ts)
    check("behind_seconds before the drop is 25", session.behind_seconds() == 25,
          str(session.behind_seconds()))
    session._commit(rec, Span(SAMPLE_RATE, SAMPLE_RATE + SAMPLE_RATE // 2))
    session._flush_outbox()
    behind = session.behind_seconds()
    check("behind_seconds becomes honest after the oldest is dropped",
          24 <= behind <= 25, str(behind))
    gate.set()
    session.stop()
    session.wait_idle(polish=False, timeout=10)


# ---------------------------------------------------------------------------
# A4: non-blocking control path (full main queue)
# ---------------------------------------------------------------------------

class StubDetector:
    in_speech = True

    def feed(self, samples):
        return []

    def flush(self):
        return []

    def reset(self):
        pass


with tempfile.TemporaryDirectory() as tmp:
    store = NoteStore(base=Path(tmp))
    session, gate = blocked_session(store)
    note1 = session.start()
    rec = session._current
    rec.last_span_end = 0
    for i in range(_MAX_JOBS):
        session._jobs.put_nowait(("noop", i))
    started = time.monotonic()
    session.stop()
    stop_elapsed = time.monotonic() - started
    check("stop() does not block on a full main queue",
          stop_elapsed < 0.5, f"{stop_elapsed:.3f}s")
    check("stop queued the finish job on the control channel",
          session._control.qsize() >= 1, str(session._control.qsize()))

    note2 = session.start()
    session._current.last_span_end = 0
    started = time.monotonic()
    new_id = session.split()
    split_elapsed = time.monotonic() - started
    check("split() does not block on a full main queue",
          split_elapsed < 0.5 and new_id and new_id != note2,
          f"{split_elapsed:.3f}s {new_id}")
    check("the control channel holds both finish jobs",
          session._control.qsize() >= 2, str(session._control.qsize()))

    session._detector = StubDetector()
    session._current.buffer.append(np.zeros(SAMPLE_RATE, np.float32))
    session._current.last_span_end = 0
    started = time.monotonic()
    session.preview_tick()
    preview_elapsed = time.monotonic() - started
    check("preview_tick() does not block on a full main queue",
          preview_elapsed < 0.2 and session._preview is not None
          and session._preview_wake.is_set(),
          f"{preview_elapsed:.3f}s")
    gate.set()
    session.stop()
    session.wait_idle(polish=False, timeout=10)


# ---------------------------------------------------------------------------
# F1: bounded control overflow with visible loss
# ---------------------------------------------------------------------------

with tempfile.TemporaryDirectory() as tmp:
    store = NoteStore(base=Path(tmp))
    recorder = Recorder()
    session, gate = blocked_session(store, listener=recorder)
    for i in range(_MAX_CONTROL_JOBS):
        session._put_control(("finish", f"fill-{i}", np.zeros(0, np.float32)))
    check("the control queue fills to its cap",
          session._control.qsize() == _MAX_CONTROL_JOBS, str(session._control.qsize()))
    overflow_ids = []
    now = int(time.time() * 1000)
    for i in range(_MAX_CONTROL_OVERFLOW + 3):
        nid = f"overflow-{i}"
        store.add({"id": nid, "createdAt": now + i, "status": PENDING,
                   "audioFileName": None, "partialText": None, "revisions": [],
                   "attempts": 0})
        overflow_ids.append(nid)
        session._put_control(("finish", nid, np.zeros(8, np.float32)))
    check("the control overflow stays bounded",
          len(session._control_overflow) == _MAX_CONTROL_OVERFLOW,
          str(len(session._control_overflow)))
    check("dropped_finishes counts the oldest overflowed finishes",
          session.dropped_finishes == 3, str(session.dropped_finishes))
    check("dropped_control_jobs matches the visible loss",
          session.dropped_control_jobs == 3, str(session.dropped_control_jobs))
    dropped_note = store.get(overflow_ids[0])
    check("a dropped finish marks its note FAILED with the reason",
          dropped_note is not None and dropped_note.get("status") == FAILED
          and "Dropped 1 finished note" in (dropped_note.get("lastError") or ""),
          str(dropped_note and (dropped_note.get("status"), dropped_note.get("lastError"))))
    kept_note = store.get(overflow_ids[-1])
    check("the newest finish survives in the overflow",
          kept_note is not None and kept_note.get("status") == PENDING,
          str(kept_note and kept_note.get("status")))
    errors = [s for s in recorder.engine_states if s[0] == "error"]
    check("the loss is surfaced as a listener status note",
          errors and "Dropped 1 finished note" in errors[0][2]
          and "Dropped 3 finished notes" in errors[-1][2], str(errors[:1] + errors[-1:]))
    gate.set()
    session.wait_idle(polish=False, timeout=10)


# ---------------------------------------------------------------------------
# F2: no blocking puts on job paths; worker retranscribe cannot self-deadlock
# ---------------------------------------------------------------------------

with tempfile.TemporaryDirectory() as tmp:
    store = NoteStore(base=Path(tmp))
    session, gate = blocked_session(store)
    for i in range(_MAX_JOBS):
        session._jobs.put_nowait(("noop", i))
    started = time.monotonic()
    session.set_engine(models.SENSE_VOICE_MODEL)
    session.set_separate_speakers(False)
    session.retranscribe("missing-note")
    elapsed = time.monotonic() - started
    check("set_engine/set_separate_speakers/retranscribe never block on a full queue",
          elapsed < 0.5, f"{elapsed:.3f}s")
    check("all three landed on the control channel",
          session._control.qsize() >= 3, str(session._control.qsize()))
    gate.set()
    session.wait_idle(polish=False, timeout=10)

with tempfile.TemporaryDirectory() as tmp:
    store = NoteStore(base=Path(tmp))
    wav = store.recordings / "legacy.wav"
    writer = WavWriter(wav)
    writer.write(np.zeros(SAMPLE_RATE, np.float32))
    writer.close()
    store.add({"id": "legacy", "createdAt": int(time.time() * 1000), "status": PENDING,
               "audioFileName": "legacy.wav", "partialText": None, "revisions": [],
               "attempts": 0})
    entered = threading.Event()
    gate = threading.Event()
    requeued = threading.Event()

    class RequeueSession(Session):
        def _load_engine(self, choice):
            entered.set()
            gate.wait(5)
            self._engine, self._engine_choice = LiveEngine(), choice
            for n in self.store.all():
                if n.get("status") in (PENDING, FAILED) and n["id"] != self.current_note \
                        and n["id"] not in self._segments and n.get("attempts", 0) < 3 \
                        and n.get("audioFileName"):
                    self.retranscribe(n["id"], "TRANSCRIPTION")
            requeued.set()

    session = RequeueSession(store, models.DEFAULT, str(VAD))
    entered.wait(2)
    for i in range(_MAX_JOBS):
        session._jobs.put_nowait(("noop", i))
    gate.set()
    returned = requeued.wait(2.0)
    check("_load_engine -> retranscribe returns with a full main queue (no self-deadlock)",
          returned)
    check("the worker thread is alive after the worker-path retranscribe",
          session._worker.is_alive())
    check("the session drains after the worker-path retranscribe",
          session.wait_idle(polish=False, timeout=10) is True)


# ---------------------------------------------------------------------------
# A5: polish deferred while recording, Qwen3 thread cap
# ---------------------------------------------------------------------------

check("Qwen3 final pass uses 1 thread on <=4 cores", final_pass_threads(1) == 1 and
      final_pass_threads(4) == 1, str(final_pass_threads(4)))
check("Qwen3 final pass uses 2 threads above 4 cores", final_pass_threads(5) == 2 and
      final_pass_threads(16) == 2, str(final_pass_threads(16)))
_orig_cpu_count = enginemod.os.cpu_count
try:
    enginemod.os.cpu_count = lambda: 4
    check("the default sizes itself from the core count (4 -> 1)", final_pass_threads() == 1)
    enginemod.os.cpu_count = lambda: 10
    check("the default sizes itself from the core count (10 -> 2)", final_pass_threads() == 2)
finally:
    enginemod.os.cpu_count = _orig_cpu_count

_orig_installed = models.final_pass_installed
models.final_pass_installed = lambda: True
try:
    with tempfile.TemporaryDirectory() as tmp:
        store = NoteStore(base=Path(tmp))

        class PolishSession(Session):
            def __init__(self, *a, **kw):
                self.polished: list[str] = []
                super().__init__(*a, **kw)

            def _load_engine(self, choice):
                self._engine, self._engine_choice = LiveEngine(), choice

            def _polish(self, note_id, samples):
                self.polished.append(note_id)

        session = PolishSession(store, models.DEFAULT, str(VAD), final_pass=True)
        note1 = session.start()
        feed_samples(session, read_wav(FIXTURES / "speech.wav"))
        session.split()
        check("recording is still going on the next note", session.recording)
        session.wait_idle(polish=False, timeout=10)
        check("polish waited in the single slot while recording",
              session._polish_slot is not None and session.polished == [],
              f"slot={session._polish_slot is not None} polished={session.polished}")
        time.sleep(0.15)
        check("polish did not start while recording", session.polished == [],
              str(session.polished))
        started = time.monotonic()
        finished = session.wait_idle(polish=True, timeout=1.0)
        check("wait_idle(polish=True) does not hang on a deferred polish",
              finished and time.monotonic() - started < 0.9,
              f"{time.monotonic() - started:.2f}s")
        session.stop()
        deadline = time.monotonic() + 3.0
        while not session.polished and time.monotonic() < deadline:
            time.sleep(0.02)
        check("the deferred polish ran once recording stopped",
              session.polished == [note1], str(session.polished))
        session.wait_idle(polish=False, timeout=5)
finally:
    models.final_pass_installed = _orig_installed


# ---------------------------------------------------------------------------
# A6: broken-model containment
# ---------------------------------------------------------------------------

_old_qwen = os.environ.get("VOICEPAD_QWEN3_DIR")
try:
    with tempfile.TemporaryDirectory() as tmp:
        bad = Path(tmp) / "bad-qwen3"
        (bad / "tokenizer").mkdir(parents=True)
        (bad / "conv_frontend.onnx").write_bytes(b"not a model")
        (bad / "encoder.int8.onnx").write_bytes(b"not a model")
        (bad / "decoder.int8.onnx").write_bytes(b"not a model")
        (bad / "tokenizer" / "vocab.json").write_text("{}")
        os.environ["VOICEPAD_QWEN3_DIR"] = str(bad)
        check("a corrupt folder looks installed", models.final_pass_installed())

        store = NoteStore(base=Path(tmp) / "store")
        recorder = Recorder()
        session = make_session(store, LiveEngine(), recorder, final_pass=True)
        stderr = io.StringIO()
        with contextlib.redirect_stderr(stderr):
            feed_wav(session, FIXTURES / "speech.wav")
            session.stop()
            session.wait_idle(polish=True, timeout=10)
            notes = store.all()
            check("a broken final pass still leaves the live note DONE",
                  len(notes) == 1 and notes[0]["status"] == DONE
                  and current_text(notes[0]) == EXPECTED
                  and len(notes[0].get("revisions") or []) == 1,
                  f"{notes[0].get('status') if notes else ''}")
            loading = [s for s in recorder.engine_states if s[0] == "loading"]
            errors = [s for s in recorder.engine_states if s[0] == "error"]
            check("the broken model is loaded at most once",
                  len(loading) == 1, f"loading={len(loading)}")
            check("the stuck loading state is cleared by an error state",
                  recorder.engine_states and recorder.engine_states[-1][0] == "error"
                  and "Final pass isn't available" in recorder.engine_states[-1][2],
                  str(recorder.engine_states[-1:] if recorder.engine_states else []))
            check("a failed polish clears the polishing state",
                  ("polishing" in [s for _, s in recorder.polish_states]
                   and recorder.polish_states[-1][1] == ""),
                  str(recorder.polish_states))

            feed_wav(session, FIXTURES / "speech.wav")
            session.stop()
            session.wait_idle(polish=True, timeout=10)
            notes = store.all()
            loading = [s for s in recorder.engine_states if s[0] == "loading"]
            errors = [s for s in recorder.engine_states if s[0] == "error"]
            check("a later note does not retry the broken model",
                  len(loading) == 1, f"loading={len(loading)}")
            check("a later note still gets its live text",
                  len(notes) == 2 and all(n["status"] == DONE and current_text(n) == EXPECTED
                                          for n in notes),
                  str([(n["status"], current_text(n)[:12]) for n in notes]))
            check("a later note reports a status line instead of polishing",
                  len(errors) >= 2, f"errors={len(errors)}")
            check("the status note is the final engine state, not stuck loading",
                  recorder.engine_states[-1][0] == "error"
                  and "Loading the final pass model" not in recorder.engine_states[-1][2],
                  str(recorder.engine_states[-1]))
        tracebacks = stderr.getvalue().count("Traceback (most recent call last)")
        check("no per-note traceback storm (at most the first failure)",
              tracebacks <= 1, f"tracebacks={tracebacks}")

    # Empty model folder: the final pass is inert, never a loading state.
    with tempfile.TemporaryDirectory() as tmp:
        empty = Path(tmp) / "empty-qwen3"
        empty.mkdir()
        os.environ["VOICEPAD_QWEN3_DIR"] = str(empty)
        check("an empty model folder is not installed", not models.final_pass_installed())
        store = NoteStore(base=Path(tmp) / "store")
        recorder = Recorder()
        session = make_session(store, LiveEngine(), recorder, final_pass=True)
        feed_wav(session, FIXTURES / "speech.wav")
        session.stop()
        session.wait_idle(polish=True, timeout=10)
        check("a missing final pass model stays inert",
              not any(s[0] in ("loading", "downloading", "error")
                      for s in recorder.engine_states),
              str(recorder.engine_states))
        notes = store.all()
        check("the note is still done", len(notes) == 1 and notes[0]["status"] == DONE)
finally:
    if _old_qwen is None:
        os.environ.pop("VOICEPAD_QWEN3_DIR", None)
    else:
        os.environ["VOICEPAD_QWEN3_DIR"] = _old_qwen


# ---------------------------------------------------------------------------
# F4: transcribe-time containment (load succeeds, transcribe raises)
# ---------------------------------------------------------------------------

class RaisingFinalEngine:
    instances = 0

    def __init__(self, model_dir=None, **kw):
        RaisingFinalEngine.instances += 1

    def transcribe(self, samples):
        raise RuntimeError("final transcribe exploded")


_orig_installed = models.final_pass_installed
_orig_qwen3 = enginemod.Qwen3FinalPass
models.final_pass_installed = lambda: True
enginemod.Qwen3FinalPass = RaisingFinalEngine
try:
    with tempfile.TemporaryDirectory() as tmp:
        store = NoteStore(base=Path(tmp))
        recorder = Recorder()
        session = make_session(store, LiveEngine(), recorder, final_pass=True)
        stderr = io.StringIO()
        with contextlib.redirect_stderr(stderr):
            feed_wav(session, FIXTURES / "speech.wav")
            session.stop()
            session.wait_idle(polish=True, timeout=10)
            feed_wav(session, FIXTURES / "speech.wav")
            session.stop()
            session.wait_idle(polish=True, timeout=10)
        notes = store.all()
        check("a transcribe-time failure still leaves both live notes DONE",
              len(notes) == 2 and all(n["status"] == DONE and current_text(n) == EXPECTED
                                      and len(n.get("revisions") or []) == 1 for n in notes),
              str([(n["status"], len(n.get("revisions") or [])) for n in notes]))
        check("the final pass engine is loaded once despite transcribe raising",
              RaisingFinalEngine.instances == 1, str(RaisingFinalEngine.instances))
        loading = [s for s in recorder.engine_states if s[0] == "loading"]
        errors = [s for s in recorder.engine_states if s[0] == "error"]
        check("the transcribe failure is not retried on the next note",
              len(loading) == 1, f"loading={len(loading)}")
        check("the transcribe failure is cached and surfaced as a status note",
              len(errors) >= 2 and "final transcribe exploded" in errors[-1][2],
              str(errors[-2:]))
        check("later notes skip polish (no new polishing state)",
              len([s for s in recorder.polish_states if s[1] == "polishing"]) == 1,
              str(recorder.polish_states))
        tracebacks = stderr.getvalue().count("Traceback (most recent call last)")
        check("at most one traceback per Session for transcribe failures",
              tracebacks <= 1, f"tracebacks={tracebacks}")
finally:
    models.final_pass_installed = _orig_installed
    enginemod.Qwen3FinalPass = _orig_qwen3


# ---------------------------------------------------------------------------
# A7: pre-VAD normalization
# ---------------------------------------------------------------------------

normalizer = AudioNormalizer()
silence = np.zeros(3200, np.float32)
out = normalizer.process(silence)
check("pure silence is not boosted (gain 1.0)",
      normalizer.gain == 1.0 and np.array_equal(out, silence) and rms(out) == 0.0,
      f"gain={normalizer.gain}")

rng = np.random.default_rng(7)
floor_noise = (rng.standard_normal(3200) * 0.002).astype(np.float32)   # rms 0.002 < 0.0027
floor_rms = rms(floor_noise)
normalizer = AudioNormalizer()
out = normalizer.process(floor_noise)
check("noise below the floor is left alone (gain 1.0, rms unchanged)",
      normalizer.gain == 1.0 and abs(rms(out) - floor_rms) < 1e-9,
      f"gain={normalizer.gain} before={floor_rms:.5f} after={rms(out):.5f}")

# Quiet tone above the floor is boosted toward target_rms and capped at max gain.
normalizer = AudioNormalizer()
t = np.arange(SAMPLE_RATE // 10) / SAMPLE_RATE
tone = (0.02 * np.sin(2 * np.pi * 200.0 * t)).astype(np.float32)  # rms ~0.014, target ~5.6
for _ in range(12):
    out = normalizer.process(tone)
check("quiet speech-level audio is boosted toward target_rms",
      normalizer.gain > 2.0 and normalizer.gain <= AudioNormalizer.MAX_GAIN
      and 0.04 <= rms(out) <= 0.09,
      f"gain={normalizer.gain:.2f} rms={rms(out):.4f}")
check("boosted output stays under the peak limit",
      float(np.max(np.abs(out))) <= AudioNormalizer.PEAK_LIMIT + 1e-6,
      str(float(np.max(np.abs(out)))))

normalizer = AudioNormalizer()
very_quiet = (0.004 * np.sin(2 * np.pi * 200.0 * t)).astype(np.float32)  # rms ~0.0028
for _ in range(40):
    out = normalizer.process(very_quiet)
check("gain never exceeds max_gain (30)",
      normalizer.gain <= AudioNormalizer.MAX_GAIN + 1e-9,
      str(normalizer.gain))

normalizer = AudioNormalizer()
loud = (0.99 * np.sin(2 * np.pi * 200.0 * t)).astype(np.float32)
out = normalizer.process(loud)
check("a loud block is peak-limited to 0.95",
      float(np.max(np.abs(out))) <= AudioNormalizer.PEAK_LIMIT + 1e-6,
      str(float(np.max(np.abs(out)))))

# Smoothing: no gain step between blocks (a click would be a boundary spike).
normalizer = AudioNormalizer()
freq = 215.0
stream = (0.01 * np.sin(2 * np.pi * freq * np.arange(int(1.5 * SAMPLE_RATE)) / SAMPLE_RATE)).astype(np.float32)
pieces = []
for at in range(0, stream.size, SAMPLE_RATE // 10):
    pieces.append(normalizer.process(stream[at: at + SAMPLE_RATE // 10]))
smooth = np.concatenate(pieces)
diffs = np.abs(np.diff(smooth))
natural = 0.01 * 2 * np.pi * freq / SAMPLE_RATE
check("gain smoothing produces no clicks",
      float(diffs.max()) < 0.02 and float(diffs.max()) < natural * 15,
      f"max step={diffs.max():.5f} (natural={natural:.5f})")

# -40 dBFS-scaled clean speech: normalized audio reaches ASR loud enough to
# transcribe, and the same normalized samples are stored and fed to the VAD.
raw = read_wav(FIXTURES / "speech.wav")
quiet = (raw * (0.01 / rms(raw))).astype(np.float32)   # rms 0.01 = -40 dBFS
normalizer = AudioNormalizer()
pieces = [normalizer.process(quiet[at: at + 1600]) for at in range(0, quiet.size, 1600)]
normalized = np.concatenate(pieces)
check("the -40 dBFS clean speech is boosted to a usable level",
      rms(normalized) > 2.5 * rms(quiet) and 0.05 <= rms(normalized) <= 0.12,
      f"in={rms(quiet):.4f} out={rms(normalized):.4f}")
check("the boosted speech keeps its peak under the limit",
      float(np.max(np.abs(normalized))) <= AudioNormalizer.PEAK_LIMIT + 1e-6)

with tempfile.TemporaryDirectory() as tmp:
    store = NoteStore(base=Path(tmp))
    engine = CaptureEngine(min_rms=0.03)
    session = make_session(store, engine)
    session.start()
    detector_inputs: list[np.ndarray] = []
    original_feed = session._detector.feed

    def capture_feed(block):
        detector_inputs.append(np.asarray(block).copy())
        return original_feed(block)

    session._detector.feed = capture_feed
    feed_samples(session, quiet)
    rec = session._current
    stored = rec.audio.array()
    fed = np.concatenate(detector_inputs)
    check("the same normalized audio goes to VAD/buffer/MemoryAudio",
          stored.size == fed.size and np.array_equal(stored, fed),
          f"stored={stored.size} fed={fed.size}")
    check("the stored audio is normalized, not the raw quiet input",
          rms(stored) > 2.5 * rms(quiet),
          f"stored rms={rms(stored):.4f} raw={rms(quiet):.4f}")
    session.stop()
    session.wait_idle(polish=False, timeout=10)
    notes = store.all()
    check("-40 dBFS clean speech transcribes through the normalizing pipeline",
          len(notes) == 1 and notes[0]["status"] == DONE
          and current_text(notes[0]) == EXPECTED,
          f"{notes[0].get('status') if notes else ''} {current_text(notes[0])[:40] if notes else ''}")


# ---------------------------------------------------------------------------
# F3: sweep-convention normalization guards (amplitude scaling 10^(dB/20))
# ---------------------------------------------------------------------------
# The release baseline sweep scales a normal-level sentence by amplitude
# (10^(dB/20)): clean -40 dB scaling -> rms 0.0015 and clean -50 dB -> rms
# 0.00047. Both are below SILENCE_RMS (0.0027), so the normalizer leaves them
# at gain 1.0 (they are NOT boosted). Measured reviewer E1 outcomes on that
# sentence, encoded here as regression guards of today's honest behavior
# (do NOT tune the floor/threshold to change these in this pass):
#   clean -40 dB scaling -> "John Fox jumps over the lazy dog." (leading word lost)
#   clean -50 dB scaling -> "Fox jumps over the lazy dog."
#   -40 dB + SNR 10 dB noise -> usable partial "Brown fox jumps over the lazy dog."
#   pure noise at any level -> never fires the VAD / no speech
for db in (-40, -50):
    scaled = (raw * (10 ** (db / 20.0))).astype(np.float32)
    check(f"fixture {db} dB amplitude scaling is below the silence floor",
          rms(scaled) < AudioNormalizer.SILENCE_RMS, f"rms={rms(scaled):.5f}")
    n = AudioNormalizer()
    pieces = [n.process(scaled[at: at + 800]) for at in range(0, scaled.size, 800)]
    out_scaled = np.concatenate(pieces)
    check(f"fixture {db} dB amplitude-scaled speech is not boosted (gain 1.0)",
          n.gain == 1.0 and np.array_equal(out_scaled, scaled),
          f"gain={n.gain} rms in={rms(scaled):.5f} out={rms(out_scaled):.5f}")

for label, target in (("clean -40 dB scaling", 0.0015), ("clean -50 dB scaling", 0.00047)):
    payload = (raw * (target / rms(raw))).astype(np.float32)
    check(f"{label} rms {target} is below the silence floor",
          rms(payload) < AudioNormalizer.SILENCE_RMS, f"rms={rms(payload):.5f}")
    n = AudioNormalizer()
    out_payload = n.process(payload)
    check(f"{label} is not boosted (gain 1.0, output rms unchanged)",
          n.gain == 1.0 and np.array_equal(out_payload, payload)
          and abs(rms(out_payload) - target) < 1e-6,
          f"gain={n.gain} rms={rms(out_payload):.5f}")

# Pure noise never fires the VAD at any level (sub-floor or boosted).
for level in (0.001, 0.003, 0.02, 0.1):
    rng_noise = np.random.default_rng(42)
    noise = rng_noise.standard_normal(6 * SAMPLE_RATE).astype(np.float32)
    noise = (noise * (level / rms(noise))).astype(np.float32)
    detector = SpeechDetector(str(VAD))
    n = AudioNormalizer()
    spans = []
    for at in range(0, noise.size, 1600):
        spans += detector.feed(n.process(noise[at: at + 1600]))
    spans += detector.flush()
    check(f"pure noise at rms {level} never fires the VAD", not spans, str(spans))


# ---------------------------------------------------------------------------
# A8: commit pre-roll backdate
# ---------------------------------------------------------------------------

def pruned_session(tmp, engine=None):
    store = NoteStore(base=Path(tmp))
    session = make_session(store, engine or LiveEngine())
    session.wait_idle(polish=False, timeout=5)
    return store, session


with tempfile.TemporaryDirectory() as tmp:
    engine = LiveEngine()
    store, session = pruned_session(tmp, engine)
    session.start()
    rec = session._current
    total = 4 * SAMPLE_RATE
    data = np.arange(total, dtype=np.float32)
    rec.buffer.append(data)
    session._commit(rec, Span(2 * SAMPLE_RATE, int(2.5 * SAMPLE_RATE)))
    session._flush_outbox()
    session.wait_idle(polish=False, timeout=5)
    check("one commit reached the engine", len(engine.received) == 1, str(len(engine.received)))
    first = engine.received[0] if engine.received else np.zeros(0, np.float32)
    expected_start = (2 * SAMPLE_RATE) - COMMIT_PREROLL_SAMPLES
    expected_end = int(2.5 * SAMPLE_RATE) + PAD
    check("commit starts a full 1.0 s before the span",
          first.size == expected_end - expected_start and first[0] == expected_start
          and first[-1] == expected_end - 1,
          f"size={first.size} first={first[0] if first.size else None}")

    # A second span: midpoint rule, previous commit end and preroll all apply;
    # consecutive commits never overlap.
    session._commit(rec, Span(3 * SAMPLE_RATE, int(3.5 * SAMPLE_RATE)))
    session._flush_outbox()
    session.wait_idle(polish=False, timeout=5)
    check("the second commit reached the engine", len(engine.received) == 2, str(len(engine.received)))
    second = engine.received[1] if len(engine.received) > 1 else np.zeros(0, np.float32)
    midpoint = (int(2.5 * SAMPLE_RATE) + 3 * SAMPLE_RATE) // 2
    check("consecutive commits do not overlap and respect the midpoint",
          second.size > 0 and second[0] >= midpoint and second[0] >= expected_end
          and second[0] == expected_end,
          f"start={second[0] if second.size else None} midpoint={midpoint} prev_end={expected_end}")
    check("the second span's audio is its own tail, not the first span repeated",
          second[-1] == int(3.5 * SAMPLE_RATE) + PAD - 1,
          str(second[-1] if second.size else None))
    session.stop()
    session.wait_idle(polish=False, timeout=5)

with tempfile.TemporaryDirectory() as tmp:
    # A span right at the start clamps at buffer start (no negative index).
    engine = LiveEngine()
    store, session = pruned_session(tmp, engine)
    session.start()
    rec = session._current
    rec.buffer.append(np.arange(2 * SAMPLE_RATE, dtype=np.float32))
    session._commit(rec, Span(SAMPLE_RATE // 2, SAMPLE_RATE))
    session._flush_outbox()
    session.wait_idle(polish=False, timeout=5)
    first = engine.received[0] if engine.received else np.zeros(0, np.float32)
    check("commit preroll clamps at the start of the buffer",
          first.size > 0 and first[0] == 0.0 and first[-1] == SAMPLE_RATE + PAD - 1,
          f"size={first.size} first={first[0] if first.size else None}")
    session.stop()
    session.wait_idle(polish=False, timeout=5)


# ---------------------------------------------------------------------------
# low_input hint (-45 dBFS sustained for 5 s while recording)
# ---------------------------------------------------------------------------


def tone(amplitude: float, seconds: float, freq: float = 220.0) -> np.ndarray:
    t = np.arange(int(seconds * SAMPLE_RATE)) / SAMPLE_RATE
    return (amplitude * np.sin(2 * np.pi * freq * t)).astype(np.float32)


with tempfile.TemporaryDirectory() as tmp:
    store = NoteStore(base=Path(tmp))
    session = make_session(store, LiveEngine())
    check("low_input is False when not recording", session.low_input is False)
    session.start()
    quiet_block = tone(0.0005, 0.1)          # rms ~0.00035 -> ~-69 dBFS
    feed_samples(session, quiet_block, block=quiet_block.size)
    for _ in range(48):
        session.feed(quiet_block)            # 4.9 s of quiet in total
    check("low_input stays False before the 5 s sustain", session.low_input is False,
          f"seconds={session._low_samples / SAMPLE_RATE:.2f}")
    session.feed(quiet_block)                # now exactly 5.0 s
    check("low_input becomes True after 5 s of quiet input", session.low_input is True,
          f"seconds={session._low_samples / SAMPLE_RATE:.2f}")
    session.stop()
    check("low_input goes back to False when recording stops",
          session.low_input is False)
    session.wait_idle(polish=False, timeout=5)

with tempfile.TemporaryDirectory() as tmp:
    store = NoteStore(base=Path(tmp))
    session = make_session(store, LiveEngine())
    session.start()
    loud_block = tone(0.1, 0.1)              # rms ~0.071 -> ~-23 dBFS
    for _ in range(60):                      # 6 s of adequate input
        session.feed(loud_block)
    check("low_input stays False on adequate input", session.low_input is False)
    # A quiet run is reset by a single adequate block (it must be consecutive).
    for _ in range(40):                      # 4 s quiet
        session.feed(quiet_block)
    check("a 4 s quiet run alone is not enough", session.low_input is False)
    session.feed(loud_block)                 # resets the streak
    for _ in range(49):                      # 4.9 s quiet again
        session.feed(quiet_block)
    check("an adequate block breaks the quiet streak", session.low_input is False)
    session.feed(quiet_block)                # 5.0 s quiet since the reset
    check("low_input returns True after a fresh 5 s quiet streak",
          session.low_input is True)
    session.stop()
    session.wait_idle(polish=False, timeout=5)
    # Feeding while not recording cannot trip the hint.
    for _ in range(60):
        session.feed(quiet_block)
    check("low_input is False after recording stopped and while idle",
          session.low_input is False)


# ---------------------------------------------------------------------------
# A8: audioPrefilter — pre-VAD normalization on (default) vs raw (0.3.3 path)
# ---------------------------------------------------------------------------

import json as _json  # noqa: E402

from voicepad.detector import NORMALIZED_THRESHOLD, RAW_THRESHOLD  # noqa: E402
from voicepad.settings import Settings  # noqa: E402

with tempfile.TemporaryDirectory() as tmp:
    base = Path(tmp)
    check("audioPrefilter defaults to on with no settings.json",
          Settings(base=base).audio_prefilter is True)
    s = Settings(base=base)
    s.audio_prefilter = False
    check("audioPrefilter false persists across a Settings reload",
          Settings(base=base).audio_prefilter is False)
    check("audioPrefilter is stored as audioPrefilter in settings.json",
          _json.loads((base / "settings.json").read_text()).get("audioPrefilter") is False)
    s.audio_prefilter = True
    check("audioPrefilter true persists across a Settings reload",
          Settings(base=base).audio_prefilter is True)

# The VAD gate is coupled to the regime on purpose: 0.65 with the normalizer
# on (boosted room noise), 0.5 with it off (raw audio, the 0.3.3 gate).
with tempfile.TemporaryDirectory() as tmp:
    store = NoteStore(base=Path(tmp))
    session = make_session(store, LiveEngine())
    check("prefilter is on by default and picks the 0.65 gate",
          session.audio_prefilter is True and session.vad_threshold == NORMALIZED_THRESHOLD)
    session.start()
    check("prefilter on: the detector gets the 0.65 threshold",
          session._detector.threshold == 0.65 == NORMALIZED_THRESHOLD,
          str(session._detector.threshold))
    session.stop()
    session.audio_prefilter = False
    session.start()
    check("prefilter off: the detector gets 0.5 on the next note",
          session._detector.threshold == 0.5 == RAW_THRESHOLD
          and session.vad_threshold == RAW_THRESHOLD,
          str(session._detector.threshold))
    session.stop()


class _RecordingDetector:
    """Stand-in VAD that records what it was fed and commits one span at the end."""

    def __init__(self):
        self.threshold = 0.5
        self.fed: list[np.ndarray] = []
        self.in_speech = False
        self._seen = 0
        self._done = False

    def feed(self, samples):
        self.fed.append(np.asarray(samples).copy())
        self._seen += samples.size
        if not self._done:
            self._done = True
            self.in_speech = True
            return [Span(0, self._seen)]
        return []

    def flush(self):
        return []

    def reset(self):
        pass


# Same quiet synthetic input (rms ~0.005) through both regimes: OFF keeps the
# raw samples byte-identical all the way to the VAD, the buffer and the ASR;
# ON boosts them (the 0.3.4 path).
for prefilter, label in ((False, "off"), (True, "on")):
    with tempfile.TemporaryDirectory() as tmp:
        store = NoteStore(base=Path(tmp))
        engine = LiveEngine()
        session = make_session(store, engine, audio_prefilter=prefilter)
        session.start()
        det = _RecordingDetector()
        session._detector = det
        quiet_in = tone(0.007, 1.0)                   # rms ~0.005 (~-46 dBFS)
        session.feed(quiet_in)
        stored = session._current.audio.array()
        fed = np.concatenate(det.fed)
        session.stop()
        session.wait_idle(polish=False, timeout=10)
        if not prefilter:
            check("prefilter off: raw samples reach the VAD byte-identical",
                  fed.size == quiet_in.size and np.array_equal(fed, quiet_in),
                  f"fed rms={rms(fed):.5f} raw rms={rms(quiet_in):.5f}")
            check("prefilter off: the buffered note audio is the raw input",
                  stored.size == quiet_in.size and np.array_equal(stored, quiet_in),
                  f"stored rms={rms(stored):.5f} raw rms={rms(quiet_in):.5f}")
            check("prefilter off: the ASR receives the raw input unboosted",
                  engine.received and np.array_equal(engine.received[0], quiet_in),
                  f"rms={rms(engine.received[0]) if engine.received else 0:.5f}")
        else:
            check("prefilter on: quiet input is boosted before the VAD",
                  rms(fed) > 2.5 * rms(quiet_in), f"fed rms={rms(fed):.5f} raw={rms(quiet_in):.5f}")
            check("prefilter on: stored audio and ASR input are the boosted samples",
                  rms(stored) > 2.5 * rms(quiet_in)
                  and engine.received
                  and abs(rms(engine.received[0]) - rms(stored)) < 1e-6,
                  f"stored={rms(stored):.4f} asr={rms(engine.received[0]) if engine.received else 0:.4f}")


class _LevelRecorder(Listener):
    def __init__(self):
        self.levels: list[float] = []

    def on_level(self, level, speech):
        self.levels.append(level)


# The meter and low_input read the RAW input in both regimes: a quiet
# prefiltered note is still shown as quiet (and hinted) even though the
# normalizer boosts it for the VAD/ASR internally.
for prefilter in (True, False):
    with tempfile.TemporaryDirectory() as tmp:
        listener = _LevelRecorder()
        session = make_session(NoteStore(base=Path(tmp)), LiveEngine(), listener,
                               audio_prefilter=prefilter)
        session.start()
        quiet_block = tone(0.007, 0.1)                # rms ~0.005 (~-46 dBFS)
        for _ in range(51):
            session.feed(quiet_block)
        label = "on" if prefilter else "off"
        expected_level = (20 * np.log10(rms(quiet_block)) + 60.0) / 60.0
        got = listener.levels[-1] if listener.levels else -1.0
        check(f"meter reads raw dBFS with prefilter {label}",
              abs(got - expected_level) < 0.01,
              f"level={got:.3f} expected(raw)={expected_level:.3f}")
        check(f"low_input still fires on quiet raw input with prefilter {label}",
              session.low_input is True)
        check(f"normalizer gain reflects the regime with prefilter {label}",
              (session._normalizer.gain == 1.0) if not prefilter
              else (session._normalizer.gain > 1.0),
              f"gain={session._normalizer.gain:.2f}")
        session.stop()
        session.wait_idle(polish=False, timeout=10)

print("session robustness test passed")
