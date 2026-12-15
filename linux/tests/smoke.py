"""Smoke test run inside the built Flatpak by CI (no microphone, no model download):

    flatpak run --command=python3 --filesystem=$PWD cc.x0t.VoicePad linux/tests/smoke.py

Proves the native pieces load (sherpa-onnx + onnxruntime, numpy, GStreamer,
GTK/libadwaita bindings) and the pure logic still behaves.
"""

import sys
import tempfile
import time
from pathlib import Path

import numpy as np

sys.path.insert(0, "/app/lib/voicepad")

from voicepad import SAMPLE_RATE, autosplit, backlog, chunks, cleanup, dates, guard, paths, speakers  # noqa: E402
from voicepad.detector import SpeechDetector  # noqa: E402
from voicepad.notes import DONE, WavWriter, new_note, read_wav  # noqa: E402
from voicepad.session import join_text  # noqa: E402

import gi  # noqa: E402

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gtk  # noqa: E402,F401


def check(name, ok):
    print(("ok   " if ok else "FAIL ") + name)
    if not ok:
        sys.exit(1)


# Silero VAD through sherpa-onnx's native library: silence finds no speech.
vad = paths.bundled_vad()
check("silero_vad.onnx is bundled", vad is not None and str(vad).startswith("/app/"))
det = SpeechDetector(str(vad))
spans = det.feed(np.zeros(SAMPLE_RATE * 2, np.float32)) + det.flush()
check("VAD hears nothing in silence", spans == [])

# Chunk planning: two utterances split at the pause when they don't fit.
S = chunks.Span
planned = chunks.plan([S(0, 100), S(300, 400)], 1000, 150, 10, chunks.LONGEST_PAUSES)
check("ChunkPlanner splits at the longest pause", len(planned) == 2)

# Auto-split never splits off a note with nothing said in it.
rule = autosplit.BY_KEY["SILENCE_3S"]
check("auto-split waits for speech", not rule.should_split(0, SAMPLE_RATE * 60, False, None, SAMPLE_RATE))
check("auto-split after 3 s of silence", rule.should_split(0, SAMPLE_RATE * 10, False, SAMPLE_RATE * 6, SAMPLE_RATE))

# The default is a 5-second pause, and any number of seconds can be picked.
check("auto-split defaults to 5 s", autosplit.DEFAULT.silence_seconds == 5)
check("a custom rule keeps its own seconds", autosplit.custom(7).badge == "7s")
seven = autosplit.from_key(autosplit.CUSTOM, 7)
check("a custom rule waits its own number of seconds",
      not seven.should_split(0, SAMPLE_RATE * 20, False, SAMPLE_RATE * 14, SAMPLE_RATE)
      and seven.should_split(0, SAMPLE_RATE * 20, False, SAMPLE_RATE * 12, SAMPLE_RATE))
check("custom seconds are kept in range",
      autosplit.custom(0).silence_seconds == 1 and autosplit.custom(99999).silence_seconds == 3600)

# Notes read relative, and the list is divided into days with absolute labels.
NOW = int(time.time() * 1000)
check("a note just made reads 'Just now'", dates.relative(NOW - 5_000) == "Just now")
check("minutes ago", dates.relative(NOW - 5 * 60_000) == "5 min ago")
check("hours ago", dates.relative(NOW - 3 * 3_600_000) == "3 h ago")
check("days ago", dates.relative(NOW - 2 * 86_400_000) == "2 d ago")
check("a month-old note shows its date", dates.relative(NOW - 45 * 86_400_000)[-4:].isdigit())
check("today's divider", dates.day_label(NOW) == "Today")
check("today's exact time stays absolute", dates.absolute(NOW).startswith("Today "))
_now = time.localtime()
_midnight = time.mktime((_now.tm_year, _now.tm_mon, _now.tm_mday, 0, 0, 0, 0, 0, -1))
check("yesterday's divider", dates.day_label(int((_midnight - 12 * 3600) * 1000)) == "Yesterday")
_old = NOW - 400 * 86_400_000
check("an older divider names the day and its year",
      dates.day_label(_old) not in ("Today", "Yesterday")
      and str(time.localtime(_old / 1000).tm_year) in dates.day_label(_old))
check("an older note's absolute time carries the year",
      str(time.localtime(_old / 1000).tm_year) in dates.absolute(_old))

check("Chinese joins without a space", join_text(["你好", "世界"]) == "你好世界")

# A decoder loop is cut to what the audio could hold; real speech is untouched
# (the full set is linux/tests/guard_test.py).
check("a decoder loop is kept once", guard.clean(" ".join(["the cat sat on the mat"] * 4), 60.0) == "the cat sat on the mat")
check("real repetition is left alone", guard.clean("no no no, I said no", 3.0) == "no no no, I said no")
check("a stalled model reads as behind", backlog.behind_seconds(134.0, 100.0) == 34)

# Separate speakers: one voice reads as before, a second one starts labelled paragraphs.
one, two = np.array([1, 0, 0], np.float32), np.array([0, 1, 0], np.float32)
tr = speakers.SpeakerTranscript()
check("one voice is not labelled", tr.add("hello there", one) == "hello there")
check("a second voice gets labelled paragraphs",
      tr.add("and hello to you", two) == "Speaker 1: hello there\n\nSpeaker 2: and hello to you")
check("a voice heard again starts its own paragraph",
      tr.add("how are you", one) == "Speaker 1: hello there\n\nSpeaker 2: and hello to you"
                                    "\n\nSpeaker 1: how are you")
check("a piece too short to fingerprint keeps the speaker before it",
      tr.add("mm", None) == "Speaker 1: hello there\n\nSpeaker 2: and hello to you\n\nSpeaker 1: how are you mm")
import sherpa_onnx  # noqa: E402
check("sherpa-onnx can fingerprint voices", hasattr(sherpa_onnx, "SpeakerEmbeddingExtractor"))

# WAV write → Opus compress → decode, through GStreamer.
with tempfile.TemporaryDirectory() as tmp:
    wav = Path(tmp) / "tone.wav"
    w = WavWriter(wav)
    t = np.arange(SAMPLE_RATE * 3) / SAMPLE_RATE
    w.write((0.3 * np.sin(2 * np.pi * 440 * t)).astype(np.float32))
    w.close()
    check("WAV round-trips", read_wav(wav).size == SAMPLE_RATE * 3)
    out = cleanup.compress(wav)
    check("Opus compression keeps the length", abs(cleanup.load_audio(out).size / SAMPLE_RATE - 3) < 0.5)

# Clean-up never deletes a pinned empty note.
old = int(time.time() * 1000) - 2 * cleanup.DAY_MS
empty = [dict(new_note(), status=DONE, createdAt=old, pinned=p) for p in (False, True)]
picked = cleanup.select(empty, cleanup.DELETE_EMPTY, cleanup.AGE_BY_KEY["NOW"], old + cleanup.DAY_MS * 3, set())
check("clean-up keeps pinned notes", len(picked) == 1 and not picked[0]["pinned"])

# The minute-scale ages: 5 minutes old is old enough for a 3-minute rule, not
# for a 15-minute one, and a 1-minute-old note waits either way. A note from
# this build has no recording at all, so the fixture carries one, the way a note
# left on disk by an older version does — clean-up only has audio to delete there.
now = int(time.time() * 1000)
note_5m = dict(new_note(), status=DONE, createdAt=now - 5 * 60_000, audioFileName="a.wav",
               revisions=[{"id": "r", "text": "hello", "timestamp": now, "source": "TRANSCRIPTION"}])
note_1m = dict(note_5m, id="young", createdAt=now - 60_000)
three = cleanup.AGE_BY_KEY["MINUTES_3"]
fifteen = cleanup.AGE_BY_KEY["MINUTES_15"]
check("3 minutes is an age", three.age_ms == 3 * 60_000)
check("a 5-minute-old note is cleaned after 3 minutes",
      [n["id"] for n in cleanup.select([note_5m], cleanup.DELETE_AUDIO, three, now, set())] == [note_5m["id"]])
check("a 5-minute-old note survives a 15-minute rule",
      cleanup.select([note_5m], cleanup.DELETE_AUDIO, fifteen, now, set()) == [])
check("a 1-minute-old note survives a 3-minute rule",
      cleanup.select([note_1m], cleanup.DELETE_AUDIO, three, now, set()) == [])
check("a note still transcribing is never cleaned",
      cleanup.select([dict(note_5m, status="IN_PROGRESS")], cleanup.DELETE_EMPTY, three, now, set()) == [])
check("the age list reads in order",
      [a.label for a in cleanup.AGES][:6] == ["Off", "Immediately", "3 minutes", "15 minutes", "30 minutes", "1 hour"])

print("smoke test passed")
