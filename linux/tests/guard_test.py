"""Checks for the transcript guard and the backlog notice — pure Python, no model:

    python linux/tests/guard_test.py
"""

import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad import backlog, guard  # noqa: E402

failed = False


def check(name, ok, detail=""):
    global failed
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail and not ok else ""))
    failed |= not ok


def words(n):
    return " ".join(f"w{i}" for i in range(1, n + 1))


# --- TranscriptGuard -------------------------------------------------------

kept = guard.clean(words(200), 5.0)
check("a runaway transcript keeps only what the audio could hold",
      len(kept.split(" ")) == guard.max_words(5.0) and kept.startswith("w1 w2 w3"), kept[:40])

phrase = "the cat sat on the mat"
check("a phrase repeated back to back is kept once", guard.clean(" ".join([phrase] * 4), 60.0) == phrase)

out = guard.clean("this is a test this is a test this is a test and then it stopped", 60.0)
check("a loop with real words after it keeps them", out == "this is a test and then it stopped", out)

for text, seconds, name in [
    ("no no no, I said no", 3.0, "real repetition is left alone"),
    ("thank you very thank you very thank you very", 10.0, "a three-word repeat is speech, not a loop"),
    ("one two three four five six seven eight", 1.0, "a short fast utterance is not cut"),
    ("First line.\nSecond line, with  double  spaces.", 10.0, "a normal transcript comes back byte for byte"),
    ("今天天气很好我们去公园散步吧" * 4, 2.0, "text without spaces is never counted"),
    ("", 3.0, "empty stays empty"),
    ("  \n ", 3.0, "blank stays blank"),
]:
    check(name, guard.clean(text, seconds) == text)

# --- Backlog ---------------------------------------------------------------

check("nothing waiting is not behind", backlog.behind_seconds(60.0, None) == 0)
check("a whisper-length wait is not behind", backlog.behind_seconds(30.0, 15.0) == 0)
check("a stalled recogniser reports how far behind it is", backlog.behind_seconds(1034.0, 1000.0) == 34)
check("the notice starts at the threshold",
      backlog.behind_seconds(25.0, 25.0 - backlog.NOTICE_SECONDS) == backlog.NOTICE_SECONDS)
check("a start in the future is not behind", backlog.behind_seconds(10.0, 20.0) == 0)

sys.exit(1 if failed else 0)
