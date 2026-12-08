"""Putting text on the system clipboard from a terminal app.

A TUI has no window, so GDK cannot own a Wayland selection for it (the call
returns success and does nothing without a focus serial). A terminal escape
(OSC 52) works only when the terminal cooperates — kitty's `clipboard_control`
can forbid it, and tmux drops passthrough unless configured. So talk to the
compositor directly:

- macOS: `pbcopy`;
- Wayland: `wl-copy` — bundled in the Flatpak, so the sandbox needs no host
  tools and no extra permissions;
- X11: `xclip`, then `xsel`;
- last: OSC 52 written to stdout, tmux/screen wrapped.

`copy()` never raises: it returns `(ok, how)` where `how` names the backend or
says why every backend failed, so a TUI can show a notification and carry on.

`VOICEPAD_CLIPBOARD` forces one backend: `pbcopy`, `wl-copy`, `xclip`, `xsel`,
`osc52`, or `none` (tests use this).
"""

import base64
import os
import shutil
import subprocess
import sys

COMMANDS = {
    "wl-copy": ["wl-copy"],
    "xclip": ["xclip", "-selection", "clipboard"],
    "xsel": ["xsel", "--clipboard", "--input"],
    "pbcopy": ["pbcopy"],
}


def _run(name: str, text: str) -> bool:
    try:
        done = subprocess.run(
            COMMANDS[name], input=text.encode(), stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL, timeout=3,
        )
        return done.returncode == 0
    except (OSError, subprocess.SubprocessError):
        return False


def osc52_sequence(text: str, tmux: bool = False, screen: bool = False) -> str:
    payload = base64.b64encode(text.encode()).decode()
    sequence = f"\x1b]52;c;{payload}\x07"
    if tmux:
        return f"\x1bPtmux;\x1b{sequence}\x1b\\"
    if screen:
        return f"\x1bP{sequence}\x1b\\"
    return sequence


def _osc52(text: str) -> bool:
    if not sys.stdout.isatty():
        return False
    try:
        sys.stdout.write(osc52_sequence(text, bool(os.environ.get("TMUX")), bool(os.environ.get("STY"))))
        sys.stdout.flush()
        return True
    except Exception:  # noqa: BLE001 — a closed terminal is not a crash
        return False


def order(platform: str | None = None, which=shutil.which) -> list[str]:
    """The backends to try here, best first."""
    platform = platform or sys.platform
    if platform == "darwin":
        return ["pbcopy", "osc52"]
    backends = [name for name in ("wl-copy", "xclip", "xsel") if which(name)]
    return backends + ["osc52"]


def copy(text: str, platform: str | None = None, which=shutil.which,
         osc52=_osc52) -> tuple[bool, str]:
    """Copy `text`; returns (worked, backend-or-reason). Never raises."""
    if not text:
        return False, "nothing to copy"
    forced = os.environ.get("VOICEPAD_CLIPBOARD", "").strip().lower()
    if forced == "none":
        return False, "clipboard disabled"
    candidates = [forced] if forced else order(platform, which)
    for name in candidates:
        if name == "osc52":
            if osc52(text):
                return True, "osc52"
        elif name in COMMANDS and _run(name, text):
            return True, name
    return False, "no clipboard tool worked"
