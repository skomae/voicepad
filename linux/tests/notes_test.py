"""notes.json from either app opens in the other, and the list can't crash on it.

The Mac app writes ISO 8601 dates and `Recordings/`; the terminal app and the
GTK window write millisecond integers. The terminal app keeps its own folder on
macOS, but a file from the Mac app is still one `VOICEPAD_DATA` away, and a
crash there is the whole screen:

    python linux/tests/notes_test.py
"""

import json
import sys
import tempfile
from datetime import datetime, timezone
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad import dates  # noqa: E402
from voicepad.notes import NoteStore, current_text, now_ms, timestamp_ms  # noqa: E402


def check(name: str, ok: bool, detail: str = ""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail else ""))
    if not ok:
        sys.exit(1)


# Both shapes of timestamp mean the same moment.
moment = datetime(2026, 11, 27, 11, 6, 18, tzinfo=timezone.utc)
ms = int(moment.timestamp() * 1000)
check("an ISO date parses to the same ms as the integer", timestamp_ms("2026-11-27T11:06:18Z") == ms)
check("an integer passes through", timestamp_ms(ms) == ms)
check("a float passes through", timestamp_ms(float(ms)) == ms)
check("junk is the epoch, not an exception", timestamp_ms("yesterday") == 0)
check("nothing is the epoch", timestamp_ms(None) == 0 and timestamp_ms(True) == 0)

# A notes.json as the Mac app writes it.
mac = [
    {
        "id": "F1644D58-ED1F-45E8-8EF7-4CF794948A72",
        "createdAt": "2026-11-27T11:06:18Z",
        "duration": 8.711625,
        "audioFileName": "F1644D58.wav",
        "status": "done",
        "archived": False,
        "pinned": False,
        "revisions": [{
            "id": "E7A0F9D3", "text": "Sorry, I think say should work now.",
            "date": "2026-11-27T11:06:27Z", "source": "transcription", "engine": "Parakeet v3",
        }],
    },
    {"id": "broken", "createdAt": "not a date", "revisions": []},
    "not a note at all",
]
with tempfile.TemporaryDirectory() as tmp:
    index = Path(tmp) / "notes.json"
    index.write_text(json.dumps(mac))
    store = NoteStore(base=Path(tmp))
    notes = store.all()
    notes.sort(key=lambda n: n["createdAt"])
    check("a Mac notes.json loads, minus its rubbish entries", len(notes) == 2, str(len(notes)))
    first = next(n for n in notes if n["createdAt"] > 0)
    check("createdAt becomes milliseconds", first["createdAt"] == ms, str(first["createdAt"]))
    check("the revision timestamp comes from `date`",
          first["revisions"][0]["timestamp"] == timestamp_ms("2026-11-27T11:06:27Z"))
    check("the text still reads", current_text(first) == "Sorry, I think say should work now.")
    check("duration becomes durationSeconds", first["durationSeconds"] == 8.711625)

    # The list sorts newest first and divides by day: nothing here may raise.
    ordered = sorted(notes, key=lambda n: n["createdAt"], reverse=True)
    check("sorting mixed timestamps works", [n["id"] for n in ordered] ==
          ["F1644D58-ED1F-45E8-8EF7-4CF794948A72", "broken"])
    labels = {dates.day_label(n["createdAt"]) for n in notes} | {dates.relative(n["createdAt"])
                                                               for n in notes}
    check("the day and relative labels are made", all(isinstance(l, str) and l for l in labels))

# The terminal app's own notes round-trip unchanged.
with tempfile.TemporaryDirectory() as tmp:
    created = now_ms()
    NoteStore(base=Path(tmp)).add({"id": "n1", "createdAt": created, "revisions": [],
                                   "pinned": False, "status": "DONE"})
    again = NoteStore(base=Path(tmp)).all()
    check("the app's own note keeps its integer timestamp", again[0]["createdAt"] == created,
          str(again[0]["createdAt"]))
print("notes test passed")
