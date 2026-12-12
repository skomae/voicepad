"""Notes and their audio: the Note.kt / NoteStore.kt schema and WavFile.kt.

Audio for a note being recorded lives in `MemoryAudio` — a list of float32
blocks, capped — and is never written to disk. The WAV helpers below are for
notes from an older build (or an import) that still carry an `audioFileName`.

One JSON file per day under `notes/` (e.g. `notes/20261209.json`, with
`notes/20261209.json.bak` as crash backup).  The Android app keeps a single
`notes.json` — the first run migrates it to day files.
"""

import datetime
import json
import os
import struct
import threading
import time
import uuid
from pathlib import Path

import numpy as np

from . import SAMPLE_RATE, paths

RECORDING, PENDING, IN_PROGRESS, DONE, FAILED = "RECORDING", "PENDING", "IN_PROGRESS", "DONE", "FAILED"

#: How much of one note's audio is kept: 30 minutes, about 115 MB as float32.
#: Past the cap audio stops accumulating rather than the process growing
#: without bound; the note keeps its text and is simply not polished.
MEMORY_CAP = 30 * 60 * SAMPLE_RATE


def now_ms() -> int:
    return int(time.time() * 1000)


def timestamp_ms(value) -> int:
    """A moment in ms. VoicePad's notes store an int; the Mac app stores an ISO
    8601 string, and a notes file from either may be opened by the other, so
    both kinds of value are accepted (anything else counts as the epoch)."""
    if isinstance(value, bool) or value is None:
        return 0
    if isinstance(value, (int, float)):
        return int(value)
    if isinstance(value, str):
        text = value.strip().replace("Z", "+00:00")
        try:
            return int(datetime.datetime.fromisoformat(text).timestamp() * 1000)
        except ValueError:
            return 0
    return 0


def _readable(note: dict) -> dict:
    """One note with the timestamps the UI sorts and formats on."""
    note["createdAt"] = timestamp_ms(note.get("createdAt") or note.get("date"))
    for revision in note.get("revisions") or []:
        revision["timestamp"] = timestamp_ms(revision.get("timestamp") or revision.get("date"))
    if "durationSeconds" not in note and "duration" in note:
        note["durationSeconds"] = float(note.get("duration") or 0.0)
    return note


def new_note() -> dict:
    nid = str(uuid.uuid4())
    return {
        "id": nid,
        "createdAt": now_ms(),
        "durationSeconds": 0.0,
        # The key stays for schema parity with the Android app, which allows
        # null; this build never writes a recording to disk.
        "audioFileName": None,
        "revisions": [],
        "status": RECORDING,
        "attempts": 0,
        "lastError": None,
        "partialText": None,
        "pinned": False,
        "pinnedAt": None,
    }


def current_text(note: dict) -> str:
    revs = note.get("revisions") or []
    return revs[-1]["text"] if revs else ""


def _day_key(ms: int) -> str:
    """YYYYMMDD from a millisecond timestamp."""
    return datetime.datetime.fromtimestamp(ms / 1000, tz=datetime.timezone.utc).strftime("%Y%m%d")


class NoteStore:
    """One JSON file per day under `notes/` (e.g. `notes/20261209.json`).

    Each file is a JSON array of notes created that day, with a `.bak` sibling
    as crash backup.  Writes are debounced: rapid updates coalesce into one
    disk write every 2 seconds at most, so a fast dictation session doesn't
    hammer the file system.
    """

    SAVE_DEBOUNCE = 2.0  # seconds

    def __init__(self, base: Path | None = None):
        self.base = base or paths.data_dir()
        self._notes_dir = self.base / "notes"
        self.recordings = self.base / "recordings"
        self.recordings.mkdir(parents=True, exist_ok=True)
        self._lock = threading.RLock()
        self._migrate_old_notes()
        self._notes_dir.mkdir(parents=True, exist_ok=True)
        self._notes: list[dict] = self._load()
        self._dirty_days: set[str] = set()
        self._save_timer: float = 0.0

    # ------------------------------------------------------------------
    # migration from a monolithic notes.json
    # ------------------------------------------------------------------

    def _migrate_old_notes(self):
        """If `notes.json` still exists (from an older version or Android),
        split it into day files and remove it."""
        old = self.base / "notes.json"
        if not old.exists() or self._notes_dir.exists() and any(self._notes_dir.iterdir()):
            return
        try:
            notes = json.loads(old.read_text())
            notes = [_readable(n) for n in notes if isinstance(n, dict) and n.get("id")]
        except (OSError, ValueError):
            return
        self._notes_dir.mkdir(parents=True, exist_ok=True)
        by_day: dict[str, list[dict]] = {}
        for n in notes:
            by_day.setdefault(_day_key(n["createdAt"]), []).append(n)
        for day, day_notes in by_day.items():
            p = self._notes_dir / f"{day}.json"
            p.write_text(json.dumps(day_notes, ensure_ascii=False, indent=2))
        # Keep the old file around, renamed to notes.json.deprecated, so a
        # rollback still works.
        bak = self.base / "notes.json.deprecated"
        os.replace(old, bak)
        # Also clean up old .bak if present.
        (self.base / "notes.json.bak").unlink(missing_ok=True)

    # ------------------------------------------------------------------
    # load / save
    # ------------------------------------------------------------------

    def _load(self) -> list[dict]:
        if not self._notes_dir.exists():
            return []
        out = []
        for f in sorted(self._notes_dir.glob("*.json")):
            if f.name.endswith(".bak.json") or f.name.count(".") > 1:
                continue
            try:
                day_notes = json.loads(f.read_text())
                out.extend(_readable(n) for n in day_notes if isinstance(n, dict) and n.get("id"))
            except (OSError, ValueError):
                # Try the .bak sibling
                bak = f.with_name(f.name + ".bak")
                if bak.exists():
                    try:
                        day_notes = json.loads(bak.read_text())
                        out.extend(_readable(n) for n in day_notes if isinstance(n, dict) and n.get("id"))
                    except (OSError, ValueError):
                        pass
        return out

    def _save(self):
        # Caller holds _lock. Debounced: writes only dirty-day files.
        now = time.monotonic()
        if now - self._save_timer < self.SAVE_DEBOUNCE:
            return
        self._save_timer = now
        self._flush_dirty()

    def _save_now(self):
        """Forces a write immediately (close, recover). Caller holds _lock."""
        self._flush_dirty()
        self._save_timer = time.monotonic()

    def flush_if_due(self) -> bool:
        """Writes dirty days once the debounce window has passed with no
        mutation to trigger a save. The app's UI tick calls this: the debounce
        may delay a write, never swallow one — a finished note sitting unflushed
        is lost if the process ends before the next mutation lands."""
        with self._lock:
            if not self._dirty_days:
                return False
            if time.monotonic() - self._save_timer < self.SAVE_DEBOUNCE:
                return False
            self._save_timer = time.monotonic()
            self._flush_dirty()
            return True

    def close(self) -> None:
        """Final write on exit: flush whatever the debounce still holds."""
        with self._lock:
            self._save_now()

    def flush_now(self) -> None:
        """Synchronous write for user-initiated changes that must not wait for
        the debounce — an edit lost to a crash in the next second is data loss."""
        with self._lock:
            self._save_now()

    def _flush_dirty(self):
        """Write every day that has changed since the last save."""
        if not self._dirty_days:
            return
        by_day: dict[str, list[dict]] = {}
        for n in self._notes:
            by_day.setdefault(_day_key(n["createdAt"]), []).append(n)
        for day in self._dirty_days:
            p = self._notes_dir / f"{day}.json"
            day_notes = by_day.get(day, [])
            if day_notes:
                tmp = p.with_name(f"{day}.json.tmp")
                tmp.write_text(json.dumps(day_notes, ensure_ascii=False, indent=2))
                if p.exists():
                    os.replace(p, p.with_name(f"{day}.json.bak"))
                os.replace(tmp, p)
            else:
                # No notes left for this day: remove the file.
                p.unlink(missing_ok=True)
                (p.with_name(f"{day}.json.bak")).unlink(missing_ok=True)
        self._dirty_days.clear()

    # ------------------------------------------------------------------
    # public API
    # ------------------------------------------------------------------

    def all(self) -> list[dict]:
        with self._lock:
            return [dict(n) for n in self._notes]

    def get(self, nid: str) -> dict | None:
        with self._lock:
            return next((dict(n) for n in self._notes if n["id"] == nid), None)

    def add(self, note: dict):
        with self._lock:
            self._notes.append(note)
            self._dirty_days.add(_day_key(note["createdAt"]))
            self._save()

    def update(self, nid: str, **fields):
        with self._lock:
            for n in self._notes:
                if n["id"] == nid:
                    n.update(fields)
                    self._dirty_days.add(_day_key(n["createdAt"]))
                    break
            self._save()

    def add_revision(self, nid: str, text: str, source: str, engine: str | None = None, language: str | None = None):
        with self._lock:
            for n in self._notes:
                if n["id"] == nid:
                    revs = n.setdefault("revisions", [])
                    if not revs or revs[-1]["text"] != text:
                        revs.append({
                            "id": str(uuid.uuid4()), "text": text, "timestamp": now_ms(),
                            "source": source, "engine": engine, "language": language,
                        })
                    if source in ("EDIT", "RESTORE"):
                        n.update(status=DONE, lastError=None, partialText=None)
                    self._dirty_days.add(_day_key(n["createdAt"]))
                    break
            self._save()

    def delete(self, nid: str):
        with self._lock:
            for n in self._notes:
                if n["id"] == nid:
                    day = _day_key(n["createdAt"])
                    if n.get("audioFileName"):
                        (self.recordings / n["audioFileName"]).unlink(missing_ok=True)
                    self._dirty_days.add(day)
                    break
            self._notes = [n for n in self._notes if n["id"] != nid]
            self._save()

    def delete_audio(self, nid: str):
        """Deletes the recording and keeps the note and its text."""
        with self._lock:
            for n in self._notes:
                if n["id"] == nid and n.get("audioFileName"):
                    (self.recordings / n["audioFileName"]).unlink(missing_ok=True)
                    n["audioFileName"] = None
                    self._dirty_days.add(_day_key(n["createdAt"]))
                    break
            self._save()

    def audio_path(self, note: dict) -> Path | None:
        name = note.get("audioFileName")
        return self.recordings / name if name else None

    def recover_after_restart(self) -> list[str]:
        """Settles notes interrupted by a crash; returns the ids that still need
        transcription.

        A note left `RECORDING` whose audio lived in memory has nothing to
        recover from: its samples died with the process. What was heard is kept
        as `DONE`, and a note with neither text nor audio is dropped. Only a
        note that still has an audio file can be queued for transcription."""
        todo = []
        with self._lock:
            kept = []
            for n in self._notes:
                if n.get("status") not in (RECORDING, IN_PROGRESS, PENDING, FAILED):
                    kept.append(n)
                    continue
                self._dirty_days.add(_day_key(n["createdAt"]))
                p = self.audio_path(n)
                has_file = p is not None and p.exists()
                if has_file:
                    if n.get("status") == RECORDING:
                        n["durationSeconds"] = repair_wav(p) / SAMPLE_RATE
                    if n.get("status") in (RECORDING, IN_PROGRESS):
                        n["status"] = PENDING
                else:
                    # Nothing on disk to work from and no way to transcribe it
                    # again: what was heard is the note, or there is no note.
                    words = (n.get("partialText") or "").strip() or current_text(n).strip()
                    n["status"] = DONE if words else None
                if n.get("status") is None:
                    continue  # an interrupted note with no words and no audio
                if n.get("status") in (PENDING, FAILED) and has_file and n.get("attempts", 0) < 3:
                    todo.append(n["id"])
                kept.append(n)
            self._notes = kept
            self._save_now()
        return todo


# --- WAV ---------------------------------------------------------------------


class MemoryAudio:
    """One note's audio, in memory only, with the surface `WavWriter` had.

    Blocks are appended as they arrive and concatenated on `array()`, so the
    final pass gets the whole note without a file ever being opened. Past
    `MEMORY_CAP` the samples are dropped and `truncated` is set: the note still
    transcribes live, it just is not polished (and nothing raises)."""

    def __init__(self, cap: int | None = None):
        self._blocks: list[np.ndarray] = []
        self.samples = 0
        self.truncated = False
        self._cap = cap

    @property
    def cap(self) -> int:
        return MEMORY_CAP if self._cap is None else self._cap

    def write(self, samples: np.ndarray):
        data = np.asarray(samples, dtype=np.float32).ravel()
        room = self.cap - self.samples
        if room <= 0:
            if data.size:
                self.truncated = True
            return
        if data.size > room:
            data = data[:room]
            self.truncated = True
        # The microphone reuses its buffer, so the block is copied in.
        self._blocks.append(data.copy())
        self.samples += data.size

    def array(self) -> np.ndarray:
        if not self._blocks:
            return np.zeros(0, np.float32)
        if len(self._blocks) == 1:
            return self._blocks[0].copy()
        return np.concatenate(self._blocks)

    def close(self):
        """Nothing to flush: the audio is already where it is kept."""


def _header(data_bytes: int) -> bytes:
    return struct.pack(
        "<4sI4s4sIHHIIHH4sI",
        b"RIFF", 36 + data_bytes, b"WAVE", b"fmt ", 16, 1, 1,
        SAMPLE_RATE, SAMPLE_RATE * 2, 2, 16, b"data", data_bytes,
    )


class WavWriter:
    """Appends 16-bit samples, rewriting the header at close (repair_wav
    fixes any header left behind by a crash)."""

    def __init__(self, path: Path):
        self.path = path
        self._f = open(path, "wb")
        self._f.write(_header(0))
        self.samples = 0

    def write(self, samples: np.ndarray):
        pcm = (np.clip(samples, -1.0, 1.0) * 32767).astype("<i2")
        self._f.write(pcm.tobytes())
        self.samples += pcm.size

    def close(self):
        self._patch()
        self._f.close()

    def _patch(self):
        self._f.flush()
        pos = self._f.tell()
        self._f.seek(0)
        self._f.write(_header(self.samples * 2))
        self._f.seek(pos)
        self._f.flush()


def repair_wav(path: Path) -> int:
    """Fixes the header of a WAV cut off mid-recording; returns its sample count."""
    size = path.stat().st_size
    samples = max(0, (size - 44) // 2)
    with open(path, "r+b") as f:
        f.write(_header(samples * 2))
    return samples


def read_wav(path: Path) -> np.ndarray:
    """16 kHz mono float samples of a WAV this app wrote (or any 16-bit mono 16 kHz WAV)."""
    data = path.read_bytes()
    at = 12
    while at + 8 <= len(data):
        cid, size = struct.unpack_from("<4sI", data, at)
        if cid == b"data":
            pcm = np.frombuffer(data[at + 8 : at + 8 + size], dtype="<i2")
            return pcm.astype(np.float32) / 32768.0
        at += 8 + size + (size & 1)
    raise ValueError(f"No audio in {path}")
