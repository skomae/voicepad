"""Notes and their audio: the Note.kt / NoteStore.kt schema and WavFile.kt.

notes.json (with notes.json.bak) holds the same fields the Android app writes,
so a notes file moves between the two; audio is 16 kHz mono 16-bit WAV.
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


def now_ms() -> int:
    return int(time.time() * 1000)


def timestamp_ms(value) -> int:
    """A moment in ms. VoicePad's notes store an int; the Mac app stores an ISO
    8601 string, and a notes.json from either may be opened by the other, so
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
        "audioFileName": f"{nid}.wav",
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


class NoteStore:
    """Every change is written to disk at once (atomically), so after a crash
    `recover_after_restart` knows which recordings still need text."""

    def __init__(self, base: Path | None = None):
        self.base = base or paths.data_dir()
        self.index = self.base / "notes.json"
        self.recordings = self.base / "recordings"
        self.recordings.mkdir(parents=True, exist_ok=True)
        self._lock = threading.RLock()
        self._notes: list[dict] = self._load()

    def _load(self) -> list[dict]:
        for f in (self.index, self.index.with_name("notes.json.bak")):
            try:
                notes = json.loads(f.read_text())
                return [_readable(n) for n in notes if isinstance(n, dict) and n.get("id")]
            except (OSError, ValueError):
                continue
        return []

    def _save(self):
        tmp = self.index.with_name("notes.json.tmp")
        tmp.write_text(json.dumps(self._notes, ensure_ascii=False, indent=2))
        if self.index.exists():
            os.replace(self.index, self.index.with_name("notes.json.bak"))
        os.replace(tmp, self.index)

    def all(self) -> list[dict]:
        with self._lock:
            return [dict(n) for n in self._notes]

    def get(self, nid: str) -> dict | None:
        with self._lock:
            return next((dict(n) for n in self._notes if n["id"] == nid), None)

    def add(self, note: dict):
        with self._lock:
            self._notes.append(note)
            self._save()

    def update(self, nid: str, **fields):
        with self._lock:
            for n in self._notes:
                if n["id"] == nid:
                    n.update(fields)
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
            self._save()

    def delete(self, nid: str):
        with self._lock:
            for n in self._notes:
                if n["id"] == nid and n.get("audioFileName"):
                    (self.recordings / n["audioFileName"]).unlink(missing_ok=True)
            self._notes = [n for n in self._notes if n["id"] != nid]
            self._save()

    def delete_audio(self, nid: str):
        """Deletes the recording and keeps the note and its text."""
        with self._lock:
            for n in self._notes:
                if n["id"] == nid and n.get("audioFileName"):
                    (self.recordings / n["audioFileName"]).unlink(missing_ok=True)
                    n["audioFileName"] = None
            self._save()

    def audio_path(self, note: dict) -> Path | None:
        name = note.get("audioFileName")
        return self.recordings / name if name else None

    def recover_after_restart(self) -> list[str]:
        """RECORDING → repaired WAV + PENDING, IN_PROGRESS → PENDING. Returns the
        ids that still need transcription."""
        todo = []
        with self._lock:
            for n in self._notes:
                if n.get("status") == RECORDING:
                    p = self.audio_path(n)
                    if p and p.exists():
                        n["durationSeconds"] = repair_wav(p) / SAMPLE_RATE
                    n["status"] = PENDING
                elif n.get("status") == IN_PROGRESS:
                    n["status"] = PENDING
                if n.get("status") in (PENDING, FAILED) and n.get("attempts", 0) < 3:
                    todo.append(n["id"])
            self._save()
        return todo


# --- WAV ---------------------------------------------------------------------

def _header(data_bytes: int) -> bytes:
    return struct.pack(
        "<4sI4s4sIHHIIHH4sI",
        b"RIFF", 36 + data_bytes, b"WAVE", b"fmt ", 16, 1, 1,
        SAMPLE_RATE, SAMPLE_RATE * 2, 2, 16, b"data", data_bytes,
    )


class WavWriter:
    """Appends 16-bit samples, rewriting the header every few seconds so a crash
    leaves a playable file (repair_wav fixes the rest)."""

    CHECKPOINT = SAMPLE_RATE * 5

    def __init__(self, path: Path):
        self.path = path
        self._f = open(path, "wb")
        self._f.write(_header(0))
        self.samples = 0
        self._since_checkpoint = 0

    def write(self, samples: np.ndarray):
        pcm = (np.clip(samples, -1.0, 1.0) * 32767).astype("<i2")
        self._f.write(pcm.tobytes())
        self.samples += pcm.size
        self._since_checkpoint += pcm.size
        if self._since_checkpoint >= self.CHECKPOINT:
            self._since_checkpoint = 0
            self._patch()

    def _patch(self):
        self._f.flush()
        pos = self._f.tell()
        self._f.seek(0)
        self._f.write(_header(self.samples * 2))
        self._f.seek(pos)
        self._f.flush()

    def close(self):
        self._patch()
        self._f.close()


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
