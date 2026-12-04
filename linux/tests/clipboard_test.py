"""Checks for the clipboard backends — no terminal, no desktop needed.

    python linux/tests/clipboard_test.py
"""

import os
import stat
import sys
import tempfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad import clipboard  # noqa: E402


def check(name, ok, detail=""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail and not ok else ""))
    if not ok:
        sys.exit(1)


def fake_tool(directory: Path, name: str, body: str):
    path = directory / name
    path.write_text(body)
    path.chmod(path.stat().st_mode | stat.S_IXUSR)
    return path


def main():
    none = lambda name: None  # noqa: E731
    any_tool = lambda name: "/usr/bin/" + name  # noqa: E731

    check("macOS tries pbcopy first",
          clipboard.order("darwin", False, which=none) == ["pbcopy", "osc52"])
    check("a Flatpak uses GDK, not host tools",
          clipboard.order("linux", True, which=any_tool) == ["gdk", "osc52"])
    check("Linux prefers Wayland's wl-copy",
          clipboard.order("linux", False, which=lambda n: "/x" if n == "wl-copy" else None)
          == ["wl-copy", "osc52"])
    check("Linux falls back to xclip then xsel",
          clipboard.order("linux", False, which=any_tool) == ["wl-copy", "xclip", "xsel", "osc52"])

    work = Path(tempfile.mkdtemp(prefix="vp-clip-"))
    out = work / "copied.txt"
    fake_tool(work, "wl-copy", '#!/bin/sh\ncat > "$VP_CLIP_OUT"\n')
    old_path, old_out = os.environ.get("PATH", ""), os.environ.get("VP_CLIP_OUT")
    os.environ["PATH"] = f"{work}:{old_path}"
    os.environ["VP_CLIP_OUT"] = str(out)
    os.environ["VOICEPAD_CLIPBOARD"] = "wl-copy"
    ok, how = clipboard.copy("hello ✓\nsecond line")
    check("wl-copy gets the exact text",
          ok and how == "wl-copy" and out.read_text() == "hello ✓\nsecond line",
          f"{ok} {how} {out.read_text() if out.exists() else '(missing)'}")

    fake_tool(work, "wl-copy", "#!/bin/sh\nexit 1\n")
    os.environ["VOICEPAD_CLIPBOARD"] = "wl-copy"
    ok, how = clipboard.copy("x")
    check("a failing tool is reported, not raised", not ok and how == "no clipboard tool worked", f"{ok} {how}")

    os.environ["VOICEPAD_CLIPBOARD"] = "osc52"
    ok, how = clipboard.copy("x", osc52=lambda text: True)
    check("OSC 52 is the last resort", ok and how == "osc52", f"{ok} {how}")

    os.environ["VOICEPAD_CLIPBOARD"] = "none"
    ok, how = clipboard.copy("x")
    check("disabled clipboard is honest about it", not ok and how == "clipboard disabled")

    sequence = clipboard.osc52_sequence("hi")
    check("OSC 52 carries base64 text",
          sequence.startswith("\x1b]52;c;") and "aGk=" in sequence and sequence.endswith("\x07"))
    check("OSC 52 is wrapped for tmux",
          clipboard.osc52_sequence("hi", tmux=True).startswith("\x1bPtmux;\x1b\x1b]52;c;"))
    check("OSC 52 is wrapped for screen",
          clipboard.osc52_sequence("hi", screen=True).startswith("\x1bP\x1b]52;c;"))

    for key in ("VOICEPAD_CLIPBOARD", "VP_CLIP_OUT"):
        os.environ.pop(key, None)
    os.environ["PATH"] = old_path
    if old_out is not None:
        os.environ["VP_CLIP_OUT"] = old_out
    print("clipboard test passed")


if __name__ == "__main__":
    main()
