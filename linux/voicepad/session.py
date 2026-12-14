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
from .detector import SpeechDetector
from .notes import DONE, FAILED, IN_PROGRESS, PENDING, MemoryAudio, NoteStore, current_text, new_note
from .text import join_text, polished_text_or_none  # noqa: F401 — re-exported for the window and the tests

PAD = SAMPLE_RATE // 4               # 0.25 s of context either side of an utterance
PREVIEW_SECONDS = 1.2                # live preview tick
PREVIEW_MAX = 20 * SAMPLE_RATE       # the preview never looks further back than this
MAX_CHUNK = {LONGEST_PAUSES: 25 * SAMPLE_RATE}
KEEP_IN_SILENCE = 2 * SAMPLE_RATE    # audio kept while nobody is speaking

# Backpressure: when the worker queue is full, drop the oldest commit rather
# than letting memory grow without bound. The model falling behind is visible
# on the behind-seconds counter — the dropped utterance is gone for good (there
# is no file to read it back from later): the note keeps the text it has.
_MAX_JOBS = 200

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
    def __init__(self, note_id: str, audio: MemoryAudio):
        self.note_id = note_id
        self.audio = audio
        self.buffer = _Buffer()
        self.last_span_end: int | None = None
        # Last moment speech was heard in this note (None: nothing said yet).
        self.last_voice_at: int | None = None


class Session:
    def __init__(self, store: NoteStore, choice: models.EngineChoice, vad_path: str,
                 listener: Listener | None = None, language: str = "",
                 final_pass: bool = False, dictionary_enabled: bool = False):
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
        self._vad_path = vad_path
        self._detector = SpeechDetector(vad_path)
        self._spectrum = spectrum.Spectrum()
        self._lock = threading.Lock()
        self._current: _Recording | None = None
        self._jobs: queue.Queue = queue.Queue(maxsize=_MAX_JOBS)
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
        # One polish at a time, one note waiting at most: a faster model falling
        # behind by a couple of notes must cost a polish, never a backlog.
        self._polish_slot: tuple[str, np.ndarray] | None = None
        self._polish_lock = threading.Lock()
        self._polish_wake = threading.Event()
        self._polishing = threading.Event()
        self._final_engine = None
        self._worker = threading.Thread(target=self._run, name="asr", daemon=True)
        self._worker.start()
        self._polish_thread = threading.Thread(target=self._run_polish, name="final-pass", daemon=True)
        self._polish_thread.start()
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
        self._detector.reset()
        self._spectrum.reset()
        # Nothing is opened for writing: the note's audio lives in this object.
        self._current = _Recording(note["id"], MemoryAudio())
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
                0, rec.audio.samples, self._detector.in_speech, rec.last_voice_at, SAMPLE_RATE)

    def feed(self, samples: np.ndarray):
        """16 kHz mono float frames from the microphone."""
        level = 0.0
        if samples.size:
            rms = float(np.sqrt(np.mean(samples * samples)))
            db = 20 * np.log10(max(rms, 1e-6))
            level = min(1.0, max(0.0, (db + 60) / 60))
        with self._lock:
            rec = self._current
            if rec is None:
                self.listener.on_level(level, False)
                return
            rec.audio.write(samples)
            rec.buffer.append(samples)
            for span in self._detector.feed(samples):
                self._commit(rec, span)
                rec.last_voice_at = max(rec.last_voice_at or 0, span.end)
            speaking = self._detector.in_speech
            now = rec.audio.samples
            if speaking:
                rec.last_voice_at = now
            self.listener.on_level(level, speaking)
            bands = self._spectrum.push(samples)
            if bands is not None:
                self.listener.on_spectrum(bands)
            if not speaking:
                # Silence is never needed again beyond what the detector may
                # still backdate a starting utterance to.
                rec.buffer.drop_before(rec.buffer.end - KEEP_IN_SILENCE)
            if self.auto_split.should_split(0, now, speaking, rec.last_voice_at, SAMPLE_RATE):
                self._finish(rec)
                self._begin()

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
        try:
            self._jobs.put_nowait(("commit", rec.note_id, audio))
        except queue.Full:
            # Worker is way behind: drop this utterance so the queue never
            # grows past its cap. With no file behind it the speech is simply
            # gone — the note keeps the text it already has — which is still
            # better than a crash or an ever-growing heap.
            self._waiting.popleft()

    def _finish(self, rec: _Recording):
        for span in self._detector.flush():
            self._commit(rec, span)
        self._detector.reset()
        rec.audio.close()
        samples = rec.audio.array()
        self.store.update(rec.note_id, durationSeconds=rec.audio.samples / SAMPLE_RATE, status=PENDING)
        self._preview = None
        # The samples travel to the worker once; after this call nothing else
        # keeps them (the note's memory dies with the _Recording).
        self._jobs.put(("finish", rec.note_id, samples))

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

    def wait_idle(self, polish: bool = True):
        """Blocks until every queued job is done (used by the headless runner),
        and by default until the final pass has finished its last note too."""
        self._jobs.join()
        if polish:
            while self._polishing.is_set() or self._polish_slot is not None:
                time.sleep(0.02)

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
            self.store.update(note_id, status=DONE if text else FAILED, partialText=text or None,
                              attempts=(self.store.get(note_id) or {}).get("attempts", 0) + 1)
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

    def _transcribe_samples(self, note_id: str, samples: np.ndarray, source: str):
        """The whole of a note's audio, transcribed in utterances (from memory)."""
        note = self.store.get(note_id)
        if note is None:  # deleted while it was waiting for a model
            return
        if samples.size < SAMPLE_RATE // 10:
            # Less than a syllable: nothing a model would find.
            self.store.update(note_id, status=DONE, partialText=None)
            self.listener.on_note_changed(note_id)
            return
        if not self._ensure_engine():
            return
        self.store.update(note_id, status=IN_PROGRESS, attempts=note.get("attempts", 0) + 1)
        self.listener.on_note_changed(note_id)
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
        with self._polish_lock:
            if self._polish_slot is not None:
                return  # still busy with another note: this one keeps its live text
            self._polish_slot = (note_id, samples)
        self._polish_wake.set()

    def _run_polish(self):
        while True:
            self._polish_wake.wait()
            self._polish_wake.clear()
            with self._polish_lock:
                item, self._polish_slot = self._polish_slot, None
                if item is not None:
                    self._polishing.set()
            if item is None:
                continue
            try:
                self._polish(*item)
            except Exception:  # noqa: BLE001 — a polish must never take the app down
                traceback.print_exc()
                self.listener.on_polish_state(item[0], "")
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
        self.listener.on_polish_state(note_id, "polishing")
        say = self.listener.on_engine_state
        try:
            engine = self._final_pass_engine(say)
            t = engine.transcribe(samples)
        except Exception:
            traceback.print_exc()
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
        starts one. A folder that will not load costs the polish, not the note."""
        if self._final_engine is not None:
            return self._final_engine
        say("loading", 1.0, "Loading the final pass model…")
        self._final_engine = engines.Qwen3FinalPass(models.final_pass_dir())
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
