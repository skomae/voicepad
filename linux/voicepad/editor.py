"""Editing a note in the user's editor.

The terminal app has no text field of its own, so a note is edited the way a
shell user expects: `$EDITOR` on a temporary file, and whatever comes back is
saved as a new revision. An editor that exits non-zero counts as a cancel, the
same convention `git commit` uses.
"""

import os
import shlex
import subprocess
import sys
import tempfile
from pathlib import Path


def command() -> list[str]:
    """The editor to use: `$EDITOR`, then `$VISUAL`, then `vi`."""
    for name in ("EDITOR", "VISUAL"):
        value = os.environ.get(name, "").strip()
        if value:
            return shlex.split(value)
    return ["vi"]


def run(text: str) -> str | None:
    """Opens `text` in the editor and returns what was saved.

    None means the editor could not be run or was cancelled, so nothing is
    saved; an unchanged file comes back as the same text and the caller decides
    what to do with it.
    """
    handle = tempfile.NamedTemporaryFile("w+", suffix=".txt", delete=False, encoding="utf-8")
    try:
        with handle:
            handle.write(text)
        try:
            result = subprocess.run([*command(), handle.name], check=False)
        except (OSError, ValueError) as e:
            print(f"editor: {e}", file=sys.stderr)
            return None
        if result.returncode != 0:
            return None
        return Path(handle.name).read_text(encoding="utf-8")
    finally:
        Path(handle.name).unlink(missing_ok=True)
