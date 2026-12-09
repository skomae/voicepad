"""A note is edited in $EDITOR, and an editor that fails changes nothing.

    python linux/tests/editor_test.py
"""

import os
import stat
import sys
import tempfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad import editor  # noqa: E402


def check(name: str, ok: bool, detail: str = ""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail and not ok else ""))
    if not ok:
        sys.exit(1)


tmp = Path(tempfile.mkdtemp(prefix="vp-editor-"))
saved = {"EDITOR": os.environ.get("EDITOR"), "VISUAL": os.environ.get("VISUAL")}


def set_editor(value):
    if value is None:
        os.environ.pop("EDITOR", None)
        os.environ.pop("VISUAL", None)
    else:
        os.environ["EDITOR"] = value


def script(name: str, body: str) -> str:
    path = tmp / name
    path.write_text(f"#!/bin/sh\n{body}\n")
    path.chmod(path.stat().st_mode | stat.S_IEXEC)
    return str(path)


try:
    # $EDITOR wins, then $VISUAL, then vi.
    set_editor("/usr/bin/vim -R")
    check("$EDITOR is used, spaces included", editor.command() == ["/usr/bin/vim", "-R"], str(editor.command()))
    os.environ.pop("EDITOR")
    os.environ["VISUAL"] = "nano"
    check("$VISUAL is the fallback", editor.command() == ["nano"], str(editor.command()))
    os.environ.pop("VISUAL")
    check("vi when neither is set", editor.command() == ["vi"], str(editor.command()))

    # An editor that rewrites the file: what comes back is what was saved.
    set_editor(script("edit.sh", 'printf "the corrected note\\n" > "$1"'))
    check("the edited text comes back", editor.run("the spoken note") == "the corrected note\n",
          repr(editor.run("the spoken note")))

    # An editor that leaves it alone: the same text, and the caller decides.
    set_editor(script("noop.sh", "true"))
    check("an unchanged file comes back unchanged", editor.run("nothing changed") == "nothing changed")

    # A cancelled editor (non-zero exit) saves nothing.
    set_editor(script("cancel.sh", "exit 1"))
    check("a cancelled edit returns None", editor.run("keep this") is None)

    # An editor that is not there must not raise into the UI.
    set_editor(str(tmp / "no-such-editor"))
    check("a missing editor returns None", editor.run("keep this") is None)

    # The temporary file is gone either way: the editor writes into TMPDIR.
    os.environ["TMPDIR"] = str(tmp / "scratch")
    (tmp / "scratch").mkdir(exist_ok=True)
    set_editor(script("again.sh", "true"))
    editor.run("x")
    left = sorted(p.name for p in (tmp / "scratch").iterdir())
    check("the temporary file is cleaned up", left == [], str(left))
    os.environ.pop("TMPDIR")
finally:
    for key, value in saved.items():
        if value is None:
            os.environ.pop(key, None)
        else:
            os.environ[key] = value

print("editor test passed")
