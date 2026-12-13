"""The window's final pass decisions, tested without a display (no GTK here).

`voicepad/finalpass_ui.py` holds the three things the GUI has to get right:
what flipping the switch does, what the download row says, and how a percentage
is worded. The widgets themselves are painted in window.py, which needs gi; this
suite proves the logic underneath them.

    python3.13 linux/tests/finalpass_ui_test.py
"""

import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad import finalpass_ui, models  # noqa: E402

SIZE = models.FINAL_PASS.size_mb


def check(name: str, ok: bool, detail: str = ""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail and not ok else ""))
    if not ok:
        sys.exit(1)


# --- the switch -------------------------------------------------------------

off = finalpass_ui.toggle(False, installed=True)
check("switching off never downloads", not off.on and not off.download)
check("switching off says so", off.message == "Final pass: off", off.message)

on = finalpass_ui.toggle(True, installed=True)
check("a model that is already here is not fetched", on.on and not on.download)
check("and the toast applies it from the next note", "next note" in on.message, on.message)

missing = finalpass_ui.toggle(True, installed=False)
check("turning it on with no model starts the download", missing.on and missing.download)
check("the toast names the size", f"~{SIZE} MB" in missing.message, missing.message)
check("the model is the final pass one", models.FINAL_PASS.key == "QWEN3_ASR")

# --- the row under it -------------------------------------------------------

here = finalpass_ui.model_row(installed=True)
check("an installed model offers nothing to click", not here.sensitive)
check("an installed model says downloaded", here.subtitle == "Downloaded", here.subtitle)

away = finalpass_ui.model_row(installed=False)
check("a missing model is clickable", away.sensitive)
check("and names the size", f"~{SIZE} MB" in away.title, away.title)

busy = finalpass_ui.model_row(installed=False, progress=0.4)
check("a download in flight is not clickable", not busy.sensitive)
check("and reports its progress", busy.subtitle == "Downloading… 40%", busy.subtitle)
# The download reports 1.0 on its last byte; the window clears the progress
# itself when the worker returns, so this stays "downloading" until then.
check("1.0 still reads as downloading, not as done",
      finalpass_ui.model_row(installed=True, progress=1.0).subtitle == "Downloading… 100%")

failed = finalpass_ui.model_row(installed=False, error="HTTP 403")
check("a failure stays clickable to retry", failed.sensitive)
check("and says why", "HTTP 403" in failed.subtitle, failed.subtitle)
check("a failure wins over a stale progress value",
      finalpass_ui.model_row(installed=False, progress=0.9, error="no network").sensitive)

# --- the percentage ---------------------------------------------------------

check("progress is floored, not rounded up", finalpass_ui.percent(0.999) == 99)
check("nothing yet is 0%", finalpass_ui.percent(0.0) == 0)
check("done is 100%", finalpass_ui.percent(1.0) == 100)
check("a percentage outside 0..1 is clamped",
      finalpass_ui.percent(-0.5) == 0 and finalpass_ui.percent(3.0) == 100)

# --- the word on a note -----------------------------------------------------

check("a note being polished carries a footer word", finalpass_ui.POLISHING == "polishing…")

print("all final pass GUI checks passed")
