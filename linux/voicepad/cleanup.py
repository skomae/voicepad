"""Automatic clean-up (NoteCleanup.kt) and audio compression (AudioArchive.kt).

Never touches a note that is recording or being transcribed; pinned notes
keep their audio and are never deleted (compression keeps them, smaller).
"""

from dataclasses import dataclass
from pathlib import Path

import numpy as np

# GStreamer is only needed to compress or decode Opus audio. The headless CLI
# (macOS, or a Linux box without the GI stack) transcribes WAVs without it.
try:
    import gi

    gi.require_version("Gst", "1.0")
    from gi.repository import Gst  # noqa: E402

    Gst.init(None)
except (ImportError, ValueError):  # no GStreamer: WAV only
    gi = None
    Gst = None

from . import SAMPLE_RATE
from .notes import DONE, IN_PROGRESS, RECORDING, current_text, read_wav

HOUR_MS = 60 * 60 * 1000
DAY_MS = 24 * HOUR_MS
MINUTE_MS = 60 * 1000
INTERVAL_MS = 60 * 1000        # how often it runs while the app is open
BIT_RATE = 24_000              # ~0.18 MB a minute instead of ~1.9 MB for WAV


@dataclass(frozen=True)
class AutoAge:
    key: str
    label: str
    age_ms: int | None  # None: off; 0: any age


AGES = [
    AutoAge("OFF", "Off", None),
    AutoAge("NOW", "Immediately", 0),
    AutoAge("MINUTES_3", "3 minutes", 3 * MINUTE_MS),
    AutoAge("MINUTES_15", "15 minutes", 15 * MINUTE_MS),
    AutoAge("MINUTES_30", "30 minutes", 30 * MINUTE_MS),
    AutoAge("HOURS_1", "1 hour", HOUR_MS),
    AutoAge("HOURS_3", "3 hours", 3 * HOUR_MS),
    AutoAge("HOURS_24", "24 hours", DAY_MS),
    AutoAge("DAYS_7", "7 days", 7 * DAY_MS),
    AutoAge("DAYS_30", "30 days", 30 * DAY_MS),
]
AGE_BY_KEY = {a.key: a for a in AGES}
OFF = AGES[0]

DELETE_EMPTY, DELETE_AUDIO, COMPRESS = "DELETE_EMPTY", "DELETE_AUDIO", "COMPRESS"


def is_empty(note: dict) -> bool:
    """Transcribed and nothing was said. A note still waiting for its text isn't empty."""
    return note.get("status") == DONE and not current_text(note).strip() and not (note.get("partialText") or "").strip()


def select(notes: list[dict], action: str, age: AutoAge, now_ms: int, busy: set[str]) -> list[dict]:
    if age.age_ms is None:
        return []
    cutoff = now_ms - age.age_ms
    out = []
    for n in notes:
        idle = n["id"] not in busy and n.get("status") not in (RECORDING, IN_PROGRESS)
        old_enough = age.age_ms == 0 or n["createdAt"] < cutoff
        if not (idle and old_enough):
            continue
        audio = n.get("audioFileName")
        if action == DELETE_EMPTY:
            ok = not n.get("pinned") and is_empty(n)
        elif action == DELETE_AUDIO:
            ok = not n.get("pinned") and audio is not None and n.get("status") == DONE and current_text(n).strip()
        else:  # COMPRESS: only finished notes, so a recording awaiting a model keeps its WAV
            ok = audio is not None and audio.endswith(".wav") and n.get("status") == DONE
        if ok:
            out.append(n)
    return out


# --- audio -------------------------------------------------------------------

def _require_gst():
    """The Gst module, or a sentence a person on macOS can act on."""
    if Gst is None:
        raise RuntimeError(
            "Opus audio needs GStreamer (PyGObject), which this Python does not have. "
            "WAV notes work without it; on macOS `brew install gstreamer pygobject3`, "
            "or leave automatic compression off."
        )
    return Gst


def compress(wav: Path) -> Path:
    """Encodes `wav` to Opus next to it and checks it decodes to the same length.
    Raises (leaving the WAV alone) if anything is off; the caller deletes the WAV."""
    Gst = _require_gst()
    out = wav.with_suffix(".opus")
    tmp = out.with_name(out.name + ".part")
    tmp.unlink(missing_ok=True)
    pipeline = Gst.parse_launch(
        "filesrc name=src ! wavparse ! audioconvert ! audioresample ! "
        f"opusenc bitrate={BIT_RATE} audio-type=voice ! oggmux ! filesink name=sink"
    )
    pipeline.get_by_name("src").set_property("location", str(wav))
    pipeline.get_by_name("sink").set_property("location", str(tmp))
    _run(pipeline)
    expected = read_wav(wav).size / SAMPLE_RATE
    actual = decode(tmp).size / SAMPLE_RATE
    if abs(actual - expected) > max(0.5, expected * 0.02):
        tmp.unlink(missing_ok=True)
        raise ValueError(f"Compressed audio is {actual:.1f} s, expected {expected:.1f} s")
    tmp.rename(out)
    return out


def decode(path: Path) -> np.ndarray:
    """Any audio file GStreamer reads, as 16 kHz mono float samples."""
    Gst = _require_gst()
    pipeline = Gst.parse_launch(
        "filesrc name=src ! decodebin ! audioconvert ! audioresample ! "
        f"audio/x-raw,format=F32LE,rate={SAMPLE_RATE},channels=1,layout=interleaved ! "
        "appsink name=sink sync=false"
    )
    pipeline.get_by_name("src").set_property("location", str(path))
    sink = pipeline.get_by_name("sink")
    parts = []
    pipeline.set_state(Gst.State.PLAYING)
    try:
        while True:
            sample = sink.emit("pull-sample")
            if sample is None:
                break
            buf = sample.get_buffer()
            ok, info = buf.map(Gst.MapFlags.READ)
            if ok:
                parts.append(np.frombuffer(info.data, dtype="<f4").copy())
                buf.unmap(info)
        msg = pipeline.get_bus().pop_filtered(Gst.MessageType.ERROR)
        if msg is not None:
            raise RuntimeError(msg.parse_error()[0].message)
    finally:
        pipeline.set_state(Gst.State.NULL)
    return np.concatenate(parts) if parts else np.zeros(0, np.float32)


def load_audio(path: Path) -> np.ndarray:
    return read_wav(path) if path.suffix == ".wav" else decode(path)


def _run(pipeline):
    Gst = _require_gst()
    pipeline.set_state(Gst.State.PLAYING)
    try:
        msg = pipeline.get_bus().timed_pop_filtered(Gst.CLOCK_TIME_NONE, Gst.MessageType.EOS | Gst.MessageType.ERROR)
        if msg.type == Gst.MessageType.ERROR:
            raise RuntimeError(msg.parse_error()[0].message)
    finally:
        pipeline.set_state(Gst.State.NULL)
