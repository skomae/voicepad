"""The recording pipeline (the core of RecordingController.kt).

Microphone frames → WAV + Silero VAD → each finished utterance is queued for
the speech model the moment its pause is detected; the sentence still in
progress is re-transcribed every 1.2 s into a live preview. Split ends the
note at that instant and starts the next without stopping the stream.

Listener callbacks arrive on background threads; the UI hops to the main loop.
"""

from __future__ import annotations

import collections
import queue
import threading
import time
import traceback

import numpy as np

from . import SAMPLE_RATE, autosplit, backlog, models, speakers
from . import engine as engines
from . import spectrum
from .chunks import LONGEST_PAUSES, UTTERANCES, plan
from .cleanup import load_audio
from .detector import SpeechDetector
from .notes import DONE, FAILED, IN_PROGRESS, PENDING, NoteStore, WavWriter, current_text, new_note
from .text import join_text  # noqa: F401 — re-exported for the window and the tests

PAD = SAMPLE_RATE // 4               # 0.25 s of context either side of an utterance
PREVIEW_SECONDS = 1.2                # live preview tick
PREVIEW_MAX = 20 * SAMPLE_RATE       # the preview never looks further back than this
MAX_CHUNK = {LONGEST_PAUSES: 25 * SAMPLE_RATE}
KEEP_IN_SILENCE = 2 * SAMPLE_RATE    # audio kept while nobody is speaking

# Auto gain: target RMS level (~-16 dBFS) so quiet and loud mics reach the
# VAD and model at a consistent level. Asymmetric rates: gain rises fast
# enough to catch quiet speech but decays slowly to avoid pumping.
_TARGET_RMS = 0.15
_AGC_RATE_UP = 0.04    # how fast gain INCREASES (4%/frame — catches quiet mics in ~2s)
_AGC_RATE_DOWN = 0.01  # how fast gain DECREASES (1%/frame — slow to avoid wobble)
_MAX_GAIN = 8.0

# Silence watchdog: restart the audio source when no speech is detected
# for this many seconds while recording is active (microphone hot-switch).
_SILENCE_WATCHDOG_SECONDS = 15

# Performance: if the model falls this many seconds behind, suggest a lighter one.
_LAG_THRESHOLD = 30
_LAG_CONSECUTIVE = 5  # how many ticks in a row before suggesting


class Listener:
    def on_level(self, level: float, speech: bool): ...
    def on_spectrum(self, bands): ...
    def on_note_started(self, note_id: str): ...
    def on_segment(self, note_id: str, text: str, full_text: str | None = None): ...
    def on_preview(self, note_id: str, text: str): ...
    def on_note_finished(self, note_id: str, text: str): ...
    def on_note_changed(self, note_id: str): ...
    def on_engine_state(self, state: str, progress: float, message: str): ...
    def on_source_stalled(self) -> None: ...
    def suggest_lighter_model(self) -> None: ...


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
    def __init__(self, note_id: str, wav: WavWriter):
        self.note_id = note_id
        self.wav = wav
        self.buffer = _Buffer()
        self.last_span_end: int | None = None
        # Last moment speech was heard in this note (None: nothing said yet).
        self.last_voice_at: int | None = None


class Session:
    def __init__(self, store: NoteStore, choice: models.EngineChoice, vad_path: str,
                 listener: Listener | None = None, language: str = "",
                 mic_sensitivity: str = "normal", settings: "Settings | None" = None):
        self.store = store
        self.listener = listener or Listener()
        self.choice = choice
        self.language = language
        self.auto_split = autosplit.OFF
        # Microphone sensitivity and debug overrides
        self.mic_sensitivity = mic_sensitivity
        vad_threshold = 0.5 if mic_sensitivity == "normal" else 0.25
        self._max_gain = 8.0 if mic_sensitivity == "normal" else 50.0
        self._target_rms = _TARGET_RMS
        self._agc_up = _AGC_RATE_UP
        self._settings = settings
        if settings is not None:
            if settings.debug_vad_threshold:
                vad_threshold = settings.debug_vad_threshold
            if settings.debug_max_gain:
                self._max_gain = settings.debug_max_gain
            if settings.debug_target_rms:
                self._target_rms = settings.debug_target_rms
            if settings.debug_agc_rate_up:
                self._agc_up = settings.debug_agc_rate_up
        # Separate speakers, off by default. The setting applies from the next
        # note: a note being recorded keeps how it started.
        self.separate_speakers = False
        self._vad_path = vad_path
        self._detector = SpeechDetector(vad_path, vad_threshold)
        self._spectrum = spectrum.Spectrum()
        self._lock = threading.Lock()
        self._current: _Recording | None = None
        self._jobs: queue.Queue = queue.Queue()
        # When each queued utterance began (time.monotonic()), oldest first: the
        # worker takes commits in order, so it drops the head as each one ends.
        self._waiting: collections.deque[float] = collections.deque()
        self._preview: tuple[str, np.ndarray] | None = None
        self._segments: dict[str, list[str]] = {}
        self._transcripts: dict[str, speakers.SpeakerTranscript] = {}
        self._embedder = None
        self._failed: set[str] = set()
        self._engine = None
        self._engine_choice: models.EngineChoice | None = None
        self._busy = threading.Event()
        self._gain: float = 1.0          # will be set by _begin from debug settings or previous note
        self._last_speech_time: float = 0.0  # time.monotonic() of last speech
        self._lag_count: int = 0      # consecutive behind- > threshold ticks
        self._lag_suggested: bool = False  # already offered to downgrade
        self._hp_prev: float = 0.0   # previous sample for high-pass filter
        self._last_vad_threshold: float = vad_threshold  # track for live changes
        self._worker = threading.Thread(target=self._run, name="asr", daemon=True)
        self._worker.start()
        self._jobs.put(("engine", choice))

    # --- recording (audio thread / UI thread) ------------------------------

    @property
    def recording(self) -> bool:
        return self._current is not None

    @property
    def current_note(self) -> str | None:
        rec = self._current
        return rec.note_id if rec else None

    def behind_seconds(self) -> int:
        """Seconds of finished speech the model has not transcribed yet, or 0
        while it keeps up; shown so a stalled model can't pass for a quiet room."""
        oldest = self._waiting[0] if self._waiting else None
        lag = backlog.behind_seconds(time.monotonic(), oldest)
        # Track consecutive lag and suggest a lighter model
        if lag >= _LAG_THRESHOLD and not self._lag_suggested:
            self._lag_count += 1
            if self._lag_count >= _LAG_CONSECUTIVE:
                self._lag_suggested = True
                self.listener.suggest_lighter_model()
        else:
            self._lag_count = 0
        return lag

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
        self._detector.reset()
        self._spectrum.reset()
        # Reset gain per note: start high so quiet mics are heard immediately.
        # The per-note learner in _finish tunes it down if the recording is loud.
        if self._settings is not None and self._settings.debug_max_gain:
            self._gain = min(self._max_gain, self._settings.debug_max_gain)
        else:
            self._gain = self._max_gain
        audio = self.store.audio_path(note)
        if audio is None:  # new_note() always names a file, but the type says maybe
            raise RuntimeError("a new note has no audio file")
        self._current = _Recording(note["id"], WavWriter(audio))
        self.listener.on_note_started(note["id"])

    def split(self) -> str | None:
        """Ends the current note now and starts the next without a gap. A note
        with nothing said in it yet is not split off."""
        with self._lock:
            rec = self._current
            if rec is None:
                return None
            if rec.last_span_end is None and not self._detector.in_speech:
                return rec.note_id
            self._finish(rec)
            self._begin()
            return self._current.note_id

    def stop(self):
        with self._lock:
            rec, self._current = self._current, None
            if rec:
                self._finish(rec)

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
                0, rec.wav.samples, self._detector.in_speech, rec.last_voice_at, SAMPLE_RATE)

    def feed(self, samples: np.ndarray):
        """16 kHz mono float frames from the microphone."""
        if samples.size:
            # Debug overrides: read live from settings so the user can adjust
            # sliders in Preferences without restarting.
            if self._settings is not None:
                if self._settings.debug_vad_threshold and self._settings.debug_vad_threshold != self._last_vad_threshold:
                    self._last_vad_threshold = self._settings.debug_vad_threshold
                    self._detector = SpeechDetector(self._vad_path, self._last_vad_threshold)
                if self._settings.debug_max_gain:
                    self._max_gain = self._settings.debug_max_gain
                if self._settings.debug_target_rms:
                    self._target_rms = self._settings.debug_target_rms
                if self._settings.debug_agc_rate_up:
                    self._agc_up = self._settings.debug_agc_rate_up
        if samples.size:
            # High-pass filter at ~80 Hz (first-order IIR) to remove subsonic
            # rumble and P-pops before the VAD and model.
            hp_alpha = 0.97  # ~80 Hz at 16 kHz
            hp = np.empty_like(samples)
            prev = self._hp_prev
            for i in range(samples.size):
                hp[i] = samples[i] - prev + hp_alpha * (hp[i - 1] if i > 0 else 0.0)
                prev = samples[i]
            self._hp_prev = prev
            samples = hp
            # No separate noise gate — the Silero VAD rejects silence and
            # non-speech audio better than any pre-filter can, and a gate
            # would only risk cutting quiet speech.
        # Auto gain: normalise level so quiet and loud mics reach the VAD
        # and model at a consistent level. Gain is only updated between notes
        # (at the start of each recording), not mid-utterance.
        if samples.size:
            rms = float(np.sqrt(np.mean(samples * samples)))
            # Apply current gain
            samples = samples * min(self._gain, self._max_gain)
            # Recompute level for the UI after gain
            rms = float(np.sqrt(np.mean(samples * samples)))
            db = 20 * np.log10(max(rms, 1e-6))
            level = min(1.0, max(0.0, (db + 60) / 60))
        else:
            level = 0.0
        with self._lock:
            rec = self._current
            if rec is None:
                self.listener.on_level(level, False)
                return
            rec.wav.write(samples)
            rec.buffer.append(samples)
            for span in self._detector.feed(samples):
                self._commit(rec, span)
                rec.last_voice_at = max(rec.last_voice_at or 0, span.end)
            speaking = self._detector.in_speech
            sample_now = rec.wav.samples
            now = time.monotonic()
            # Debounce VAD so brief noise pops don't reset the split timer.
            # Only sustained speech (>10 frames ~0.5s) counts for splitting.
            if speaking:
                self._speech_debounce = getattr(self, "_speech_debounce", 0) + 1
            else:
                self._speech_debounce = max(0, getattr(self, "_speech_debounce", 0) - 2)
            split_speech = self._speech_debounce > 10
            # Only update last_voice_at at the START of a new utterance
            # (transition from silent → speech), so the split timer counts
            # from the last real speech, not from continuous VAD chatter.
            was_speech = getattr(self, "_was_split_speech", False)
            if split_speech and not was_speech:
                rec.last_voice_at = sample_now
                self._last_speech_time = now
            self.listener.on_level(level, speaking)
            bands = self._spectrum.push(samples)
            if bands is not None:
                self.listener.on_spectrum(bands)
            if not speaking:
                # Silence is never needed again beyond what the detector may
                # still backdate a starting utterance to.
                rec.buffer.drop_before(rec.buffer.end - KEEP_IN_SILENCE)
            if self.auto_split.should_split(0, sample_now, split_speech, rec.last_voice_at, SAMPLE_RATE):
                self._finish(rec)
                self._begin()
            # Silence watchdog: if no speech for a while, the microphone may
            # have been disconnected or switched. Signal the UI to restart.
            if rec.last_voice_at is not None and not speaking:
                elapsed = now - self._last_speech_time
                if elapsed >= _SILENCE_WATCHDOG_SECONDS:
                    self._last_speech_time = now  # reset to avoid spamming
                    self.listener.on_source_stalled()
            # Store VAD state for next frame's utterance-start detection
            self._was_split_speech = split_speech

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
        self._jobs.put(("wake",))

    def _commit(self, rec: _Recording, span):
        start = span.start - PAD
        if rec.last_span_end is not None:
            start = max(start, (rec.last_span_end + span.start) // 2)
        end = min(span.end + PAD, rec.buffer.end)
        audio = rec.buffer.slice(max(0, start), end)
        rec.last_span_end = span.end
        rec.buffer.drop_before(span.end)
        self._preview = None
        self._waiting.append(time.monotonic() - (rec.buffer.end - span.start) / SAMPLE_RATE)
        self._jobs.put(("commit", rec.note_id, audio))

    def _finish(self, rec: _Recording):
        for span in self._detector.flush():
            self._commit(rec, span)
        self._detector.reset()
        rec.wav.close()
        self.store.update(rec.note_id, durationSeconds=rec.wav.samples / SAMPLE_RATE, status=PENDING)
        self._preview = None
        self._jobs.put(("finish", rec.note_id))
        # Estimate gain for the next note from this note's audio.
        # Read the first ~1s of the recording (before speech starts) to
        # measure the silence RMS, then set gain to reach target.
        try:
            raw = rec.wav.path.read_bytes()
            if len(raw) > 16000 * 2:  # at least 1s of 16-bit audio
                pcm = np.frombuffer(raw[44:44 + 16000 * 2], dtype="<i2").astype(np.float32) / 32768.0
                silent_rms = float(np.sqrt(np.mean(pcm * pcm)))
                if silent_rms > 1e-6:
                    new_gain = self._target_rms / silent_rms
                    self._gain = max(0.1, min(self._max_gain, new_gain))
        except Exception:
            pass

    # --- model control ------------------------------------------------------

    def set_engine(self, choice: models.EngineChoice):
        self.choice = choice
        self._jobs.put(("engine", choice))

    def set_separate_speakers(self, on: bool):
        """Turns voice separation on or off; a model load or release happens on
        the worker thread, so the window never waits for a download."""
        self.separate_speakers = on
        self._jobs.put(("speakers", on))

    def retranscribe(self, note_id: str, source: str = "RETRANSCRIPTION"):
        """Transcribes a saved note again from its WAV (recovery, or on request)."""
        self._jobs.put(("file", note_id, source))

    def wait_idle(self):
        """Blocks until every queued job is done (used by the headless runner)."""
        self._jobs.join()

    # --- worker -------------------------------------------------------------

    def _run(self):
        while True:
            try:
                job = self._jobs.get(timeout=0.2)
            except queue.Empty:
                self._run_preview()
                continue
            try:
                self._handle(job)
            except Exception as e:  # keep the worker alive whatever a model does
                traceback.print_exc()
                if job[0] in ("commit", "file", "finish"):
                    self._failed.add(job[1])
                    self.store.update(job[1], lastError=str(e))
            finally:
                if job[0] == "commit" and self._waiting:
                    self._waiting.popleft()
                self._jobs.task_done()
            if self._jobs.empty():
                self._run_preview()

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
            _, note_id, audio = job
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
            self._finish_note(job[1])
        elif kind == "file":
            self._transcribe_file(job[1], job[2])

    def _finish_note(self, note_id: str):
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
            # Audio is on disk: transcribe the whole file once a model is ready.
            self.store.update(note_id, status=FAILED if text else PENDING, partialText=text or None,
                              attempts=(self.store.get(note_id) or {}).get("attempts", 0) + 1)
            if self._engine is not None:
                self.retranscribe(note_id, "TRANSCRIPTION")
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

    def _transcribe_file(self, note_id: str, source: str):
        note = self.store.get(note_id)
        if note is None:
            return
        path = self.store.audio_path(note)
        if path is None or not path.exists():
            self.store.update(note_id, status=DONE)
            return
        if not self._ensure_engine():
            return
        self.store.update(note_id, status=IN_PROGRESS, attempts=note.get("attempts", 0) + 1)
        self.listener.on_note_changed(note_id)
        samples = load_audio(path)
        det = SpeechDetector(self._vad_path)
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
        chunks = plan(spans, samples.size, MAX_CHUNK.get(grouping, 20 * SAMPLE_RATE), PAD, grouping)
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
        if text:
            self.store.add_revision(note_id, text, source, self._engine_choice.short_name, language)
        self.store.update(note_id, status=DONE, partialText=None, lastError=None)
        self.listener.on_note_finished(note_id, text)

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
        # Recordings made while no model was ready get their text now.
        for n in self.store.all():
            if n.get("status") in (PENDING, FAILED) and n["id"] != self.current_note \
                    and n["id"] not in self._segments and n.get("attempts", 0) < 3:
                self.retranscribe(n["id"], "TRANSCRIPTION")
