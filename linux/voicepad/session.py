"""The recording pipeline (the core of RecordingController.kt).

Microphone frames → Silero VAD → each finished utterance is queued for the
speech model the moment its pause is detected; the sentence still in progress
is re-transcribed every 1.2 s into a live preview. Split ends the note at that
instant and starts the next without stopping the stream.

The audio of the note being recorded is held in memory and never written to a
disk; when the note is finished its samples go to the worker once (to be
transcribed if the live pass failed) and, if the final pass is on, to a
separate thread that re-transcribes the whole clip with Qwen3-ASR and appends a
better revision. Nothing waits on the polish.

Listener callbacks arrive on background threads; the UI hops to the main loop.
"""

import collections
import queue
import threading
import time
import traceback

import numpy as np

from . import SAMPLE_RATE, autosplit, backlog, dictionary, models, speakers
from . import engine as engines
from . import spectrum
from .chunks import LONGEST_PAUSES, UTTERANCES, plan
from .cleanup import load_audio
from .detector import NORMALIZED_THRESHOLD, RAW_THRESHOLD, SpeechDetector
from .notes import DONE, FAILED, IN_PROGRESS, PENDING, MemoryAudio, NoteStore, current_text, new_note
from .text import join_text, polished_text_or_none  # noqa: F401 — re-exported for the window and the tests

PAD = SAMPLE_RATE // 4               # 0.25 s of context either side of an utterance
#: Total pre-roll kept before each committed utterance: a short leading word
#: ("The ...") needs more than a quarter second to survive the VAD's start.
COMMIT_PREROLL = 1.0
COMMIT_PREROLL_SAMPLES = int(COMMIT_PREROLL * SAMPLE_RATE)
#: A quiet-input hint for the UI: recording input stayed below -45 dBFS for
#: five consecutive seconds (a wrong/contending mic or a gated capture).
LOW_INPUT_DB = -45.0
LOW_INPUT_SECONDS = 5.0
PREVIEW_SECONDS = 1.2                # live preview tick
PREVIEW_MAX = 20 * SAMPLE_RATE       # the preview never looks further back than this
MAX_CHUNK = {LONGEST_PAUSES: 25 * SAMPLE_RATE}
KEEP_IN_SILENCE = 2 * SAMPLE_RATE    # audio kept while nobody is speaking

# Backpressure: when the worker queue is full, drop the oldest commit rather
# than letting memory grow without bound. The model falling behind is visible
# on the behind-seconds counter — the dropped utterance is gone for good (there
# is no file to read it back from later): the note keeps the text it has.
_MAX_JOBS = 200
#: Control jobs (a finished note's audio, model switches) wait here so a full
#: transcription queue can never block the microphone or the UI thread.
_MAX_CONTROL_JOBS = 32
#: Overflow for the control queue when the worker is wedged. Also bounded:
#: past this cap the oldest overflowed job is dropped with a visible count.
_MAX_CONTROL_OVERFLOW = 8


class AudioNormalizer:
    """Boost-only smoothed RMS normalisation, before VAD and ASR.

    Port of Android's `AudioLevel.normalize` (target 0.08, max gain 30, peak
    limit 0.95) with a silence floor and per-block gain smoothing: quiet
    speech is brought up to a usable level, silence/noise below the floor is
    never boosted, and gain changes are ramped across a block so they cannot
    click. The same normalised samples go to the VAD, the live buffer, the
    in-memory note and the ASR, so timestamps stay aligned."""

    TARGET_RMS = 0.08
    MAX_GAIN = 30.0
    SILENCE_RMS = 0.0027
    PEAK_LIMIT = 0.95
    ATTACK = 0.5      # raising the gain toward quiet speech
    RELEASE = 0.5     # lowering it again; ramped across the block, never a step

    def __init__(self):
        self._gain = 1.0

    @property
    def gain(self) -> float:
        return self._gain

    def reset(self):
        self._gain = 1.0

    def process(self, samples: np.ndarray) -> np.ndarray:
        data = np.asarray(samples, dtype=np.float32).ravel()
        if data.size == 0:
            return data.copy()
        rms = float(np.sqrt(np.mean(data.astype(np.float64) ** 2)))
        if rms < self.SILENCE_RMS:
            # Never amplify the noise floor or pure silence.
            target = 1.0
        else:
            target = min(self.MAX_GAIN, max(1.0, self.TARGET_RMS / rms))
        peak = float(np.max(np.abs(data)))
        if peak > 0.0 and peak * target > self.PEAK_LIMIT:
            target = self.PEAK_LIMIT / peak
        coeff = self.ATTACK if target > self._gain else self.RELEASE
        new_gain = self._gain + (target - self._gain) * coeff
        start_gain = self._gain
        if new_gain == start_gain:
            out = data * np.float32(new_gain)
        else:
            gains = np.linspace(start_gain, new_gain, data.size, dtype=np.float32)
            out = data * gains
        self._gain = new_gain
        # Final safety peak limit, matching AudioLevel.normalize.
        peak_out = float(np.max(np.abs(out))) if out.size else 0.0
        if peak_out > self.PEAK_LIMIT:
            scale = self.PEAK_LIMIT / peak_out
            out = out * np.float32(scale)
            self._gain = new_gain * scale
        return out.astype(np.float32, copy=False)

# The final pass is offered a note only when it is substantial enough to be
# worth the wait and short enough that the model reads all of it.
POLISH_MIN_SECONDS = 2
POLISH_MAX_SECONDS = 300


class Listener:
    def on_level(self, level: float, speech: bool): ...
    def on_spectrum(self, bands): ...
    def on_note_started(self, note_id: str): ...
    def on_segment(self, note_id: str, text: str, full_text: str | None = None): ...
    def on_preview(self, note_id: str, text: str): ...
    def on_note_finished(self, note_id: str, text: str): ...
    def on_note_changed(self, note_id: str): ...
    def on_engine_state(self, state: str, progress: float, message: str): ...
    def on_polish_state(self, note_id: str, state: str): ...


class _Buffer:
    """Recent samples of one note, addressed from the note's first sample;
    audio already committed is dropped so length is bounded by disk only."""

    def __init__(self):
        self.offset = 0
        self.parts: list[np.ndarray] = []
        self.size = 0

    @property
    def end(self) -> int:
        return self.offset + self.size

    def append(self, s: np.ndarray):
        self.parts.append(s)
        self.size += s.size

    def slice(self, start: int, end: int) -> np.ndarray:
        data = np.concatenate(self.parts) if len(self.parts) != 1 else self.parts[0]
        self.parts = [data] if data.size else []
        return data[max(0, start - self.offset) : max(0, end - self.offset)].copy()

    def drop_before(self, pos: int):
        if pos <= self.offset:
            return
        data = np.concatenate(self.parts) if self.parts else np.zeros(0, np.float32)
        cut = min(pos - self.offset, data.size)
        data = data[cut:]
        self.parts = [data] if data.size else []
        self.offset += cut
        self.size = data.size


class _Recording:
    def __init__(self, note_id: str, audio: MemoryAudio, prefilter: bool = True):
        self.note_id = note_id
        self.audio = audio
        # Whether this note's audio is normalised before the VAD and the ASR;
        # fixed at the note's start, so a toggle never changes the regime
        # under a detector already running.
        self.prefilter = prefilter
        self.buffer = _Buffer()
        self.last_span_end: int | None = None
        # End of the audio already handed to a commit, so consecutive commits
        # never overlap each other.
        self.last_commit_end: int | None = None
        # Last moment speech was heard in this note (None: nothing said yet).
        self.last_voice_at: int | None = None


class Session:
    def __init__(self, store: NoteStore, choice: models.EngineChoice, vad_path: str,
                 listener: Listener | None = None, language: str = "",
                 final_pass: bool = False, dictionary_enabled: bool = False,
                 audio_prefilter: bool = True):
        self.store = store
        self.listener = listener or Listener()
        self.choice = choice
        self.language = language
        # The dictionary is off unless the setting says otherwise: one gate
        # (dictionary.enabled()) covers rule application in every engine — live,
        # preview, retranscribe and final pass — and the edit flow's word offer.
        dictionary.set_enabled(dictionary_enabled)
        self.auto_split = autosplit.OFF
        # Separate speakers, off by default. The setting applies from the next
        # note: a note being recorded keeps how it started.
        self.separate_speakers = False
        # The final pass (Qwen3-ASR on finished notes), off by default.
        self.final_pass = final_pass
        # Pre-VAD normalization, on by default (the 0.3.4 behavior). Off feeds
        # raw audio to the VAD and the ASR (0.3.3); like the speaker setting,
        # it takes effect from the next note.
        self._audio_prefilter = bool(audio_prefilter)
        self._vad_path = vad_path
        self._detector_threshold = self.vad_threshold
        self._detector = SpeechDetector(vad_path, self._detector_threshold)
        self._spectrum = spectrum.Spectrum()
        self._lock = threading.Lock()
        self._current: _Recording | None = None
        self._normalizer = AudioNormalizer()
        self._jobs: queue.Queue = queue.Queue(maxsize=_MAX_JOBS)
        self._control: queue.Queue = queue.Queue(maxsize=_MAX_CONTROL_JOBS)
        self._control_overflow: collections.deque = collections.deque()
        self._control_overflow_lock = threading.Lock()
        self._dropped_finishes = 0
        self._dropped_control_jobs = 0
        # When each queued utterance began (time.monotonic()). Entries are
        # removed by their own job (completed or dropped), never by popleft.
        self._waiting: collections.deque[float] = collections.deque()
        self._waiting_lock = threading.Lock()
        self._dropped_count = 0
        # Consecutive samples of quiet input in the current recording, and the
        # lock the UI paint path shares with the mic callback.
        self._low_lock = threading.Lock()
        self._low_samples = 0
        # Commits are queued outside session._lock, after the audio state is
        # updated: no put ever happens while the lock is held.
        self._outbox: list[tuple] = []
        self._outbox_lock = threading.Lock()
        self._preview: tuple[str, np.ndarray] | None = None
        self._preview_wake = threading.Event()
        self._segments: dict[str, list[str]] = {}
        self._transcripts: dict[str, speakers.SpeakerTranscript] = {}
        self._embedder = None
        self._failed: set[str] = set()
        self._engine = None
        self._engine_choice: models.EngineChoice | None = None
        self._busy = threading.Event()
        # One polish at a time, one note waiting at most: a faster model falling
        # behind by a couple of notes must cost a polish, never a backlog.
        self._polish_slot: tuple[str, np.ndarray] | None = None
        self._polish_lock = threading.Lock()
        self._polish_wake = threading.Event()
        self._polishing = threading.Event()
        self._final_engine = None
        self._final_engine_attempted = False
        self._final_engine_error: str | None = None
        self._final_transcribe_error: str | None = None
        self._final_pass_message = ""
        self._worker = threading.Thread(target=self._run, name="asr", daemon=True)
        self._worker.start()
        self._polish_thread = threading.Thread(target=self._run_polish, name="final-pass", daemon=True)
        self._polish_thread.start()
        self._put_control(("engine", choice))

    # --- recording (audio thread / UI thread) ------------------------------

    @property
    def recording(self) -> bool:
        return self._current is not None

    @property
    def current_note(self) -> str | None:
        rec = self._current
        return rec.note_id if rec else None

    @property
    def audio_prefilter(self) -> bool:
        """Normalise input before VAD/ASR (True, the 0.3.4 default) or feed the
        raw samples through (False, the 0.3.3 path)."""
        return self._audio_prefilter

    @audio_prefilter.setter
    def audio_prefilter(self, value: bool):
        # Takes effect from the next note's start (_begin snapshots it and
        # rebuilds the detector if the threshold regime changed).
        self._audio_prefilter = bool(value)

    @property
    def vad_threshold(self) -> float:
        """The Silero gate that matches the audio regime: 0.65 with the
        prefilter on (the normalizer lifts room noise between utterances),
        0.5 with it off (raw audio, the 0.3.3 gate). Coupled on purpose —
        see detector.py."""
        return NORMALIZED_THRESHOLD if self._audio_prefilter else RAW_THRESHOLD

    @property
    def low_input(self) -> bool:
        """True while recording if the mean input stayed below -45 dBFS for
        5+ consecutive seconds (read by the UI paint path; thread-safe)."""
        with self._low_lock:
            samples = self._low_samples
        return self.recording and samples >= LOW_INPUT_SECONDS * SAMPLE_RATE

    @property
    def dropped_utterances(self) -> int:
        """Cumulative count of utterances dropped because the queue was full."""
        with self._waiting_lock:
            return self._dropped_count

    @property
    def dropped_finishes(self) -> int:
        """Cumulative count of finished notes dropped by the control overflow."""
        with self._control_overflow_lock:
            return self._dropped_finishes

    @property
    def dropped_control_jobs(self) -> int:
        """Cumulative count of control jobs (finish/engine/...) dropped."""
        with self._control_overflow_lock:
            return self._dropped_control_jobs

    def _wake_worker(self):
        self._preview_wake.set()

    def behind_seconds(self) -> int:
        """Seconds of finished speech the model has not transcribed yet, or 0
        while it keeps up; shown so a stalled model can't pass for a quiet room."""
        with self._waiting_lock:
            oldest = self._waiting[0] if self._waiting else None
        return backlog.behind_seconds(time.monotonic(), oldest)

    def start(self) -> str:
        with self._lock:
            if self._current is None:
                self._begin()
            return self._current.note_id

    def _begin(self):
        note = new_note()
        self.store.add(note)
        self._segments[note["id"]] = []
        # The setting applies from this note's start; a note already running
        # keeps how it started.
        if self.separate_speakers:
            self._transcripts[note["id"]] = speakers.SpeakerTranscript()
        # The prefilter setting and its VAD threshold are fixed per note: the
        # detector is rebuilt only when the threshold regime changed, so a
        # running note keeps its detector and its threshold together.
        prefilter = self._audio_prefilter
        threshold = NORMALIZED_THRESHOLD if prefilter else RAW_THRESHOLD
        if threshold != self._detector_threshold:
            self._detector = SpeechDetector(self._vad_path, threshold)
            self._detector_threshold = threshold
        self._detector.reset()
        self._spectrum.reset()
        self._normalizer.reset()
        with self._low_lock:
            self._low_samples = 0
        # Nothing is opened for writing: the note's audio lives in this object.
        self._current = _Recording(note["id"], MemoryAudio(), prefilter)
        self.listener.on_note_started(note["id"])

    def split(self) -> str | None:
        """Ends the current note now and starts the next without a gap. A note
        with nothing said in it yet is not split off."""
        payload = None
        with self._lock:
            rec = self._current
            if rec is None:
                return None
            if rec.last_span_end is None and not self._detector.in_speech:
                return rec.note_id
            payload = self._finish(rec)
            self._begin()
            new_id = self._current.note_id
        self._flush_outbox()
        if payload is not None:
            self._put_control(("finish", *payload))
        return new_id

    def stop(self):
        payload = None
        with self._lock:
            rec, self._current = self._current, None
            if rec:
                payload = self._finish(rec)
        with self._low_lock:
            self._low_samples = 0
        self._flush_outbox()
        if payload is not None:
            self._put_control(("finish", *payload))
        self._maybe_wake_polish()

    def split_total(self) -> float:
        """The length of the window the countdown is running in, in seconds.

        A silence rule counts its pause; an interval rule counts its interval,
        plus the grace period while someone is still talking."""
        rule = self.auto_split
        speaking = self._detector.in_speech
        if rule.silence_seconds is not None and not speaking:
            return float(rule.silence_seconds)
        if rule.every_minutes is not None:
            return float(rule.every_minutes * 60 + (autosplit.GRACE_SECONDS if speaking else 0))
        return 0.0

    def seconds_to_split(self) -> float | None:
        """How long until the auto-split fires, for the status line."""
        with self._lock:
            rec = self._current
            if rec is None:
                return None
            return self.auto_split.seconds_until_split(
                0, rec.audio.samples, self._detector.in_speech, rec.last_voice_at, SAMPLE_RATE)

    def feed(self, samples: np.ndarray):
        """16 kHz mono float frames from the microphone."""
        level = 0.0
        db = -120.0
        if samples.size:
            rms = float(np.sqrt(np.mean(samples * samples)))
            db = 20 * np.log10(max(rms, 1e-6))
            level = min(1.0, max(0.0, (db + 60) / 60))
        finish_payload = None
        with self._lock:
            rec = self._current
            if rec is None:
                self.listener.on_level(level, False)
                return
            # Low-input hint: consecutive quiet time in the current recording,
            # measured in audio durations so it is independent of feed pacing.
            if samples.size:
                with self._low_lock:
                    if db < LOW_INPUT_DB:
                        self._low_samples += samples.size
                    else:
                        self._low_samples = 0
            # Normalise once, before anything sees the audio: the VAD, the live
            # buffer, the in-memory note and the ASR all get the same samples,
            # so timestamps and committed audio stay aligned. With the prefilter
            # off (audioPrefilter false) the raw frames take the same path, as
            # 0.3.3 did — the normalizer is bypassed entirely.
            norm = self._normalizer.process(samples) if rec.prefilter else samples
            rec.audio.write(norm)
            rec.buffer.append(norm)
            for span in self._detector.feed(norm):
                self._commit(rec, span)
                rec.last_voice_at = max(rec.last_voice_at or 0, span.end)
            speaking = self._detector.in_speech
            now = rec.audio.samples
            if speaking:
                rec.last_voice_at = now
            self.listener.on_level(level, speaking)
            bands = self._spectrum.push(norm)
            if bands is not None:
                self.listener.on_spectrum(bands)
            if not speaking:
                # Silence is never needed again beyond what the detector may
                # still backdate a starting utterance to.
                rec.buffer.drop_before(rec.buffer.end - KEEP_IN_SILENCE)
            if self.auto_split.should_split(0, now, speaking, rec.last_voice_at, SAMPLE_RATE):
                finish_payload = self._finish(rec)
                self._begin()
        self._flush_outbox()
        if finish_payload is not None:
            self._put_control(("finish", *finish_payload))

    def preview_tick(self):
        """Queues the sentence in progress for a fast re-transcription."""
        with self._lock:
            rec = self._current
            if rec is None or not self._detector.in_speech:
                return
            end = rec.buffer.end
            start = max(end - PREVIEW_MAX, rec.buffer.offset, (rec.last_span_end or 0))
            if end - start < SAMPLE_RATE // 2:
                return
            self._preview = (rec.note_id, rec.buffer.slice(start, end))
        self._preview_wake.set()

    def _commit(self, rec: _Recording, span):
        # Backdate a full COMMIT_PREROLL before the span, but keep consecutive
        # commits from overlapping: the midpoint rule and the previous commit's
        # end both cap how far back this one may start.
        start = max(0, span.start - COMMIT_PREROLL_SAMPLES)
        if rec.last_span_end is not None:
            start = max(start, (rec.last_span_end + span.start) // 2)
        if rec.last_commit_end is not None:
            start = max(start, rec.last_commit_end)
        start = max(0, start)
        end = min(span.end + PAD, rec.buffer.end)
        if end < start:
            end = start
        audio = rec.buffer.slice(start, end)
        rec.last_span_end = span.end
        rec.last_commit_end = end
        rec.buffer.drop_before(span.end)
        self._preview = None
        started_at = time.monotonic() - (rec.buffer.end - span.start) / SAMPLE_RATE
        with self._outbox_lock:
            self._outbox.append(("commit", rec.note_id, audio, started_at))

    def _finish(self, rec: _Recording):
        """Ends a recording; returns the finish payload for the control channel."""
        for span in self._detector.flush():
            self._commit(rec, span)
        self._detector.reset()
        rec.audio.close()
        samples = rec.audio.array()
        self.store.update(rec.note_id, durationSeconds=rec.audio.samples / SAMPLE_RATE, status=PENDING)
        self._preview = None
        # The samples travel to the worker once; after this call nothing else
        # keeps them (the note's memory dies with the _Recording).
        return rec.note_id, samples

    # --- queueing -----------------------------------------------------------

    def _put_control(self, job):
        """A control job never blocks: the caller may be the mic or UI thread.

        The bounded control queue is backed by a bounded overflow deque. Over
        the cap the OLDEST overflowed job is dropped with a visible count, and
        a dropped finish marks its note FAILED instead of vanishing silently."""
        dropped = None
        dropped_count = 0
        with self._control_overflow_lock:
            if not self._control_overflow:
                try:
                    self._control.put_nowait(job)
                    self._wake_worker()
                    return
                except queue.Full:
                    pass
            self._control_overflow.append(job)
            while len(self._control_overflow) > _MAX_CONTROL_OVERFLOW:
                dropped = self._control_overflow.popleft()
                self._dropped_control_jobs += 1
                if dropped and dropped[0] == "finish":
                    self._dropped_finishes += 1
                dropped_count = self._dropped_control_jobs
        if dropped is not None:
            self._report_dropped_control(dropped, dropped_count)
        self._wake_worker()

    def _report_dropped_control(self, job, count: int):
        """Surfaces a control-queue loss to the listener and the note store."""
        kind = job[0] if job else "control"
        plural = "s" if count != 1 else ""
        if kind == "finish":
            message = f"Dropped {count} finished note{plural} (worker stalled)"
            try:
                self.store.update(job[1], status=FAILED, lastError=message)
                self.listener.on_note_changed(job[1])
            except Exception:
                try:
                    traceback.print_exc()
                except Exception:
                    pass
        else:
            message = f"Dropped {count} queued {kind} job{plural} (worker stalled)"
        self._notify_engine_error(message)

    def _flush_outbox(self):
        with self._outbox_lock:
            jobs, self._outbox = self._outbox, []
        for job in jobs:
            self._enqueue_commit(job)

    def _enqueue_commit(self, job):
        with self._waiting_lock:
            self._waiting.append(job[3])
        while True:
            try:
                self._jobs.put_nowait(job)
                self._wake_worker()
                return
            except queue.Full:
                dropped = self._drop_oldest_commit()
                if dropped is not None:
                    with self._waiting_lock:
                        self._dropped_count += 1
                    continue
                # No queued commit to evict (the queue is full of other jobs):
                # this new utterance is the one that is lost.
                with self._waiting_lock:
                    try:
                        self._waiting.remove(job[3])
                    except ValueError:
                        pass
                    self._dropped_count += 1
                return

    def _drop_oldest_commit(self):
        """Removes the oldest queued commit job, returning it or None."""
        dropped = None
        with self._jobs.mutex:
            dq = self._jobs.queue
            for i, queued in enumerate(dq):
                if queued and queued[0] == "commit":
                    dropped = queued
                    del dq[i]
                    self._jobs.unfinished_tasks -= 1
                    if self._jobs.unfinished_tasks == 0:
                        self._jobs.all_tasks_done.notify_all()
                    self._jobs.not_full.notify()
                    break
        if dropped is not None:
            with self._waiting_lock:
                try:
                    self._waiting.remove(dropped[3])
                except ValueError:
                    pass
        return dropped

    def _forget_waiting(self, job):
        with self._waiting_lock:
            timestamp = job[3] if len(job) > 3 else None
            if timestamp is None:
                if self._waiting:
                    self._waiting.popleft()
                return
            try:
                self._waiting.remove(timestamp)
            except ValueError:
                pass

    # --- model control ------------------------------------------------------

    def set_engine(self, choice: models.EngineChoice):
        self.choice = choice
        self._put_control(("engine", choice))

    def set_separate_speakers(self, on: bool):
        """Turns voice separation on or off; a model load or release happens on
        the worker thread, so the window never waits for a download."""
        self.separate_speakers = on
        self._put_control(("speakers", on))

    def retranscribe(self, note_id: str, source: str = "RETRANSCRIPTION"):
        """Transcribes a saved note again from its WAV (recovery, or on request).

        Routed through the control channel: never blocks, even when called from
        the worker thread (_load_engine) while the main queue is full."""
        self._put_control(("file", note_id, source))

    @staticmethod
    def _join_queue(q: queue.Queue, deadline: float | None) -> bool:
        if deadline is None:
            q.join()
            return True
        with q.all_tasks_done:
            while q.unfinished_tasks:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    return False
                q.all_tasks_done.wait(remaining)
        return True

    def wait_idle(self, polish: bool = True, timeout: float | None = None) -> bool:
        """Blocks until every queued job is done (used by the headless runner),
        and by default until the final pass has finished its last note too.

        `timeout` (seconds, default None: wait forever) bounds the wait so the
        quit path cannot hang on a wedged worker; returns False on timeout."""
        deadline = None if timeout is None else time.monotonic() + max(0.0, timeout)
        while True:
            ok = self._join_queue(self._control, deadline)
            if ok:
                ok = self._join_queue(self._jobs, deadline)
            with self._control_overflow_lock:
                overflow = bool(self._control_overflow)
            if ok and not overflow:
                break
            if not ok:
                return False
            if deadline is not None and time.monotonic() >= deadline:
                return False
            time.sleep(0.01)
        if polish:
            while self._polishing.is_set() or self._polish_slot is not None:
                if deadline is not None and time.monotonic() >= deadline:
                    return False
                # A polish deferred until recording stops cannot start yet.
                if self.recording and not self._polishing.is_set():
                    break
                time.sleep(0.02)
        return True

    # --- worker -------------------------------------------------------------

    def _take_commits_for(self, note_id: str) -> list[tuple]:
        """Removes queued commits for one note so its finish can run now."""
        taken: list[tuple] = []
        with self._jobs.mutex:
            dq = self._jobs.queue
            if not dq:
                return taken
            remaining = collections.deque()
            for job in dq:
                if job and job[0] == "commit" and job[1] == note_id:
                    taken.append(job)
                else:
                    remaining.append(job)
            if not taken:
                return taken
            self._jobs.queue = remaining
            self._jobs.not_full.notify_all()
        return taken

    def _drain_control(self):
        """Handles control jobs (finish, ...) before any main-queue job."""
        while True:
            from_queue = False
            try:
                job = self._control.get_nowait()
                from_queue = True
            except queue.Empty:
                with self._control_overflow_lock:
                    job = self._control_overflow.popleft() if self._control_overflow else None
                if job is None:
                    return
            if job[0] == "finish":
                for pending in self._take_commits_for(job[1]):
                    self._handle_guarded(pending, done=self._jobs.task_done)
            self._handle_guarded(job, done=self._control.task_done if from_queue else None)

    def _handle_guarded(self, job, done=None):
        """Runs one job; every part of the failure path is itself guarded, so
        the worker thread can never die from error reporting either."""
        try:
            self._handle(job)
        except Exception as e:
            try:
                traceback.print_exc()
            except Exception:
                pass
            try:
                if job and job[0] in ("commit", "file", "finish"):
                    self._failed.add(job[1])
                    self.store.update(job[1], lastError=str(e))
            except Exception:
                try:
                    traceback.print_exc()
                except Exception:
                    pass
        finally:
            try:
                if job and job[0] == "commit":
                    self._forget_waiting(job)
            except Exception:
                try:
                    traceback.print_exc()
                except Exception:
                    pass
            if done is not None:
                try:
                    done()
                except Exception:
                    pass

    def _run(self):
        while True:
            try:
                self._drain_control()
                if self._preview_wake.is_set():
                    self._preview_wake.clear()
                    self._run_preview()
                    continue
                try:
                    job = self._jobs.get(timeout=0.05)
                except queue.Empty:
                    self._preview_wake.wait(0.05)
                    continue
                self._handle_guarded(job, done=self._jobs.task_done)
                if self._jobs.empty():
                    self._run_preview()
            except Exception:
                # Keep the ASR thread alive whatever happens (even a broken
                # error-reporting path or a callback).
                try:
                    traceback.print_exc()
                except Exception:
                    pass
                try:
                    time.sleep(0.01)
                except Exception:
                    pass

    def _handle(self, job):
        kind = job[0]
        if kind == "engine":
            self._load_engine(job[1])
        elif kind == "speakers":
            if job[1]:
                self._ensure_embedder()
            else:
                self._release_embedder()
        elif kind == "commit":
            _, note_id, audio = job[:3]
            if not self._ensure_engine():
                self._failed.add(note_id)
                return
            t = self._engine.transcribe(audio)
            if t.text:
                transcript = self._transcripts.get(note_id)
                if transcript is not None:
                    text = transcript.add(t.text, self._embedding(audio), t.language)
                else:
                    parts = self._segments.setdefault(note_id, [])
                    parts.append(t.text)
                    text = join_text(parts)
                self._last_language = t.language
                self.store.update(note_id, partialText=text)
                self.listener.on_segment(note_id, t.text, text)
        elif kind == "finish":
            self._finish_note(job[1], job[2])
        elif kind == "file":
            self._transcribe_file(job[1], job[2])

    def _finish_note(self, note_id: str, samples: np.ndarray | None = None):
        if (self.store.get(note_id) or {}).get("editedAt"):
            # The user corrected this note in their editor while it was still
            # transcribing: their words win over the transcript on its way in.
            self.store.update(note_id, status=DONE, partialText=None, lastError=None)
            self.listener.on_note_finished(note_id, current_text(self.store.get(note_id) or {}))
            return
        transcript = self._transcripts.pop(note_id, None)
        parts = self._segments.pop(note_id, [])
        text = transcript.text if transcript is not None else join_text(parts)
        if note_id in self._failed or self._engine is None:
            self._failed.discard(note_id)
            has_audio = samples is not None and samples.size > 0
            if has_audio and self._ensure_engine():
                # The audio only exists in memory and this is the only moment it
                # can be read: transcribe the whole note now, or lose it.
                self._transcribe_samples(note_id, samples, "TRANSCRIPTION")
                return
            # No model and no file to read later: what was heard is the note.
            current = self.store.get(note_id) or {}
            keep = text or (current.get("partialText") or "").strip()
            if keep:
                self.store.update(note_id, status=DONE, partialText=keep, lastError=None,
                                  attempts=current.get("attempts", 0) + 1)
                self.listener.on_note_changed(note_id)
            else:
                # Nothing was said: don't keep an empty note around.
                self.store.delete(note_id)
                self.listener.on_note_changed(note_id)
            return
        if not text:
            # Nothing was said: don't keep an empty note around.
            self.store.delete(note_id)
            self.listener.on_note_changed(note_id)
            return
        self.store.add_revision(note_id, text, "TRANSCRIPTION", self._engine_choice.short_name,
                                getattr(self, "_last_language", None))
        self.store.update(note_id, status=DONE, partialText=None, lastError=None)
        self.listener.on_note_finished(note_id, text)
        self._offer_final_pass(note_id, samples, text)

    def _settle_empty(self, note_id: str):
        """Empty transcription: keep whatever live text exists, or drop the note."""
        note = self.store.get(note_id)
        if note is None:
            return
        partial = (note.get("partialText") or "").strip()
        existing = current_text(note).strip()
        if partial:
            self.store.update(note_id, status=DONE, partialText=partial, lastError=None)
            self.listener.on_note_finished(note_id, partial)
        elif existing:
            self.store.update(note_id, status=DONE, partialText=None, lastError=None)
            self.listener.on_note_finished(note_id, existing)
        else:
            # Nothing was said: don't keep an empty note around.
            self.store.delete(note_id)
            self.listener.on_note_changed(note_id)

    def _transcribe_samples(self, note_id: str, samples: np.ndarray, source: str):
        """The whole of a note's audio, transcribed in utterances (from memory)."""
        note = self.store.get(note_id)
        if note is None:  # deleted while it was waiting for a model
            return
        if samples.size < SAMPLE_RATE // 10:
            # Less than a syllable: nothing a model would find.
            self._settle_empty(note_id)
            return
        if not self._ensure_engine():
            return
        self.store.update(note_id, status=IN_PROGRESS, attempts=note.get("attempts", 0) + 1)
        self.listener.on_note_changed(note_id)
        try:
            det = SpeechDetector(self._vad_path, self.vad_threshold)
            spans = []
            for at in range(0, samples.size, SAMPLE_RATE):
                spans += det.feed(samples[at : at + SAMPLE_RATE])
            spans += det.flush()
            # Told apart by voice, every chunk has to be one utterance, even for a
            # model that would otherwise pack several into one call.
            transcript = None
            if self.separate_speakers and self._ensure_embedder():
                transcript = speakers.SpeakerTranscript()
                grouping = UTTERANCES
            else:
                grouping = self._engine.grouping
            chunks = plan(spans, samples.size, MAX_CHUNK.get(grouping, 20 * SAMPLE_RATE),
                          PAD, grouping)
            texts, language = [], None
            for chunk in chunks:
                audio = np.concatenate([samples[s.start : s.end] for s in chunk])
                t = self._engine.transcribe(audio)
                if t.text:
                    texts.append(t.text)
                    language = language or t.language
                    if transcript is not None:
                        transcript.add(t.text, self._embedding(audio), t.language)
            text = transcript.text if transcript is not None else join_text(texts)
        except Exception as e:
            # A recovery pass that fails must settle FAILED with whatever live
            # text exists, never sit IN_PROGRESS forever.
            try:
                traceback.print_exc()
            except Exception:
                pass
            try:
                current = self.store.get(note_id) or {}
                partial = (current.get("partialText") or "").strip() or None
                self.store.update(note_id, status=FAILED, partialText=partial, lastError=str(e))
                self.listener.on_note_changed(note_id)
            except Exception:
                try:
                    traceback.print_exc()
                except Exception:
                    pass
            return
        if not text:
            self._settle_empty(note_id)
            return
        self.store.add_revision(note_id, text, source, self._engine_choice.short_name, language)
        self.store.update(note_id, status=DONE, partialText=None, lastError=None)
        self.listener.on_note_finished(note_id, text)
        self._offer_final_pass(note_id, samples, text)

    def _transcribe_file(self, note_id: str, source: str):
        """A note from a build that still kept its audio, or an import."""
        note = self.store.get(note_id)
        if note is None:
            return
        path = self.store.audio_path(note)
        if path is None or not path.exists():
            self.store.update(note_id, status=DONE)
            return
        self._transcribe_samples(note_id, load_audio(path), source)

    def _embedding(self, audio: np.ndarray):
        """The voice fingerprint of one utterance, or None if that isn't possible."""
        if not self._ensure_embedder():
            return None
        try:
            return self._embedder.embed(audio)
        except Exception:  # noqa: BLE001 — a failed fingerprint must not lose the text
            traceback.print_exc()
            return None

    def _run_preview(self):
        p, self._preview = self._preview, None
        if p is None or self._engine is None:
            return
        note_id, audio = p
        try:
            t = self._engine.transcribe(audio, preview=True)
        except Exception:
            traceback.print_exc()
            return
        # Only show it if no commit superseded it meanwhile.
        if self.current_note == note_id and self._jobs.empty():
            self.listener.on_preview(note_id, t.text)

    # --- the final pass (Qwen3-ASR 0.6B) -----------------------------------

    def _maybe_wake_polish(self):
        """Re-offers a deferred polish once recording has stopped."""
        with self._polish_lock:
            ready = self._polish_slot is not None and not self.recording
        if ready:
            self._polish_wake.set()

    def _notify_engine_error(self, message: str):
        try:
            self.listener.on_engine_state("error", 0.0, message)
        except Exception:
            try:
                traceback.print_exc()
            except Exception:
                pass

    def _notify_final_pass_unavailable(self):
        message = self._final_pass_message or "Final pass isn't available"
        self._notify_engine_error(message)

    def _offer_final_pass(self, note_id: str, samples: np.ndarray | None, text: str):
        """Hands a finished note's audio to the polish thread, if it is worth it."""
        if not self.final_pass or samples is None or not samples.size:
            return
        seconds = samples.size / SAMPLE_RATE
        if not (POLISH_MIN_SECONDS <= seconds <= POLISH_MAX_SECONDS):
            return
        if not (text or "").strip():
            return
        if not models.final_pass_installed():
            # The model is a 937 MB download and only the settings action starts
            # one: a note never does it behind the user's back.
            return
        if self._final_engine_error is not None or self._final_transcribe_error is not None:
            # The final pass already failed once this session: skip later notes
            # quietly (just a status line), never retry or storm the traceback.
            self._notify_final_pass_unavailable()
            return
        with self._polish_lock:
            if self._polish_slot is not None:
                return  # still busy with another note: this one keeps its live text
            self._polish_slot = (note_id, samples)
            wake = not self.recording
        if wake:
            self._polish_wake.set()

    def _run_polish(self):
        while True:
            self._polish_wake.wait()
            self._polish_wake.clear()
            with self._polish_lock:
                if self.recording:
                    # Deferred: the slot keeps the note's samples, and stop()
                    # wakes the polish thread when recording ends.
                    continue
                item, self._polish_slot = self._polish_slot, None
                if item is not None:
                    self._polishing.set()
            if item is None:
                continue
            try:
                self._polish(*item)
            except Exception:  # noqa: BLE001 — a polish must never take the app down
                traceback.print_exc()
                try:
                    self.listener.on_polish_state(item[0], "")
                except Exception:
                    pass
            finally:
                self._polishing.clear()

    def _polish(self, note_id: str, samples: np.ndarray):
        """Re-transcribes one finished note and appends a better revision.

        The note's live text is the floor: the polish only ever adds a revision,
        and only when the new text passes the length guard."""
        note = self.store.get(note_id)
        if note is None:  # the user deleted it while it waited
            return
        revisions = note.get("revisions") or []
        if not revisions:
            return
        live = revisions[-1]
        live_text = live.get("text") or ""
        if live.get("source") != "TRANSCRIPTION" or note.get("editedAt"):
            return  # corrected by hand: their words stay the note
        if self._final_engine_error is not None or self._final_transcribe_error is not None:
            # The final pass already failed earlier this session: don't retry.
            self._notify_final_pass_unavailable()
            self.listener.on_polish_state(note_id, "")
            return
        self.listener.on_polish_state(note_id, "polishing")
        say = self.listener.on_engine_state
        try:
            engine = self._final_pass_engine(say)
        except Exception:
            traceback.print_exc()
            self.listener.on_polish_state(note_id, "")
            return
        try:
            t = engine.transcribe(samples)
        except Exception as e:
            # A loaded model that raises while transcribing is cached too: at
            # most one traceback per Session, later notes skip with a status line.
            self._final_transcribe_error = str(e) or e.__class__.__name__
            self._final_pass_message = f"Final pass isn't available: {self._final_transcribe_error}"
            traceback.print_exc()
            self._notify_final_pass_unavailable()
            self.listener.on_polish_state(note_id, "")
            return
        better = polished_text_or_none(live_text, t.text)
        if better is None:
            self.listener.on_polish_state(note_id, "")
            return
        # Read the note again: it may have been edited or deleted meanwhile.
        now = self.store.get(note_id)
        if now is None:
            self.listener.on_polish_state(note_id, "")
            return
        revisions = now.get("revisions") or []
        if (not revisions or now.get("editedAt")
                or revisions[-1].get("text") != live_text
                or revisions[-1].get("source") != "TRANSCRIPTION"):
            self.listener.on_polish_state(note_id, "")
            return
        before = len(revisions)
        self.store.add_revision(note_id, better, "FINAL_PASS", engines.FINAL_PASS_ENGINE,
                                t.language)
        self.listener.on_note_changed(note_id)
        after = (self.store.get(note_id) or {}).get("revisions") or []
        # add_revision drops a duplicate: saying "Polished" when nothing was
        # appended would be a lie.
        self.listener.on_polish_state(note_id, "polished" if len(after) > before else "")

    def _final_pass_engine(self, say):
        """Loads Qwen3-ASR once, on the polish thread, reporting progress.

        Never downloads: a download is 937 MB and only the settings action
        starts one. A folder that will not load costs the polish, not the note,
        and the load is attempted at most once per Session: the failure is
        cached and the stuck loading state is cleared via an error state."""
        if self._final_transcribe_error is not None:
            raise RuntimeError(self._final_pass_message or "final pass model failed to transcribe")
        if self._final_engine is not None:
            return self._final_engine
        if self._final_engine_error is not None:
            raise RuntimeError(self._final_pass_message or "final pass model failed to load")
        if self._final_engine_attempted:
            raise RuntimeError(self._final_pass_message or "final pass model failed to load")
        self._final_engine_attempted = True
        say("loading", 1.0, "Loading the final pass model…")
        try:
            engine = engines.Qwen3FinalPass(models.final_pass_dir())
        except Exception as e:
            self._final_engine_error = str(e) or e.__class__.__name__
            self._final_pass_message = f"Final pass isn't available: {self._final_engine_error}"
            try:
                say("error", 0.0, self._final_pass_message)
            except Exception:
                pass
            raise
        self._final_engine = engine
        say("ready", 1.0, "")
        return self._final_engine

    def _ensure_engine(self) -> bool:
        if self._engine is None and self._engine_choice is None:
            self._load_engine(self.choice)
        return self._engine is not None

    def _ensure_embedder(self) -> bool:
        """Loads the voice model, downloading it once (28 MB) if needed."""
        if self._embedder is not None:
            return True
        say = self.listener.on_engine_state
        try:
            if not speakers.is_installed():
                say("downloading", 0.0, f"Downloading the voice model (~{speakers.SIZE_MB} MB)…")
                speakers.install(lambda p: say("downloading", p,
                                               f"Downloading the voice model… {int(p * 100)}%"))
            say("loading", 1.0, "Loading the voice model…")
            self._embedder = speakers.Embedder()
            say("ready", 1.0, "")
        except Exception as e:  # noqa: BLE001 — notes still transcribe, just unlabelled
            traceback.print_exc()
            self._embedder = None
            say("error", 0.0, f"Speaker separation isn't available: {e}")
            return False
        return True

    def _release_embedder(self):
        if self._embedder is not None:
            try:
                self._embedder.close()
            except Exception:  # noqa: BLE001
                traceback.print_exc()
            self._embedder = None

    def _load_engine(self, choice: models.EngineChoice):
        if self._engine is not None and self._engine_choice == choice:
            return
        self._engine, self._engine_choice = None, choice
        say = self.listener.on_engine_state
        try:
            if not models.is_installed(choice):
                say("downloading", 0.0, f"Downloading {choice.short_name} (~{choice.size_mb} MB)…")
                models.install(choice, lambda p: say("downloading", p, f"Downloading {choice.short_name}… {int(p * 100)}%"))
            say("loading", 1.0, f"Loading {choice.short_name}…")
            try:
                self._engine = engines.load(choice, self.language)
            except Exception:
                # A broken or partial download: fetch it fresh once.
                models.discard(choice)
                models.install(choice, lambda p: say("downloading", p, f"Downloading {choice.short_name}… {int(p * 100)}%"))
                self._engine = engines.load(choice, self.language)
            say("ready", 1.0, choice.short_name)
        except Exception as e:
            traceback.print_exc()
            self._engine = None
            say("error", 0.0, f"{choice.short_name} isn't available: {e}")
            return
        # Recordings that still have their audio file get their text now. A note
        # from this build has no file to read, so it is not queued.
        for n in self.store.all():
            if n.get("status") in (PENDING, FAILED) and n["id"] != self.current_note \
                    and n["id"] not in self._segments and n.get("attempts", 0) < 3 \
                    and n.get("audioFileName"):
                self.retranscribe(n["id"], "TRANSCRIPTION")
