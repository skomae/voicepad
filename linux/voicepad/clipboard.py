"""Putting text on the system clipboard from a terminal app.

Terminal escape sequences (OSC 52) are the only portable *in-band* way, but a
terminal may ignore them, a multiplexer may drop them, and some terminals choke
on them. So try the platform's real clipboard first:

- inside a Flatpak: GDK's clipboard through the compositor (host tools like
  `wl-copy` are invisible from the sandbox);
- macOS: `pbcopy`;
- Linux: `wl-copy` (Wayland), `xclip`, then `xsel` (X11);
- last: OSC 52 written to stdout, tmux/screen wrapped.

`copy()` never raises: it returns `(ok, how)` where `how` names the backend or
says why every backend failed, so a TUI can show a notification and carry on.

`VOICEPAD_CLIPBOARD` forces one backend: `pbcopy`, `wl-copy`, `xclip`, `xsel`,
`gdk`, `osc52`, or `none` (tests use this).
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
    command = COMMANDS[name]
    try:
        done = subprocess.run(
            command, input=text.encode(), stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL, timeout=3,
        )
        return done.returncode == 0
    except (OSError, subprocess.SubprocessError):
        return False


def _gdk(text: str) -> bool:
    """GTK's clipboard. Works inside the Flatpak (Wayland/X11 socket)."""
    try:
        import gi

        gi.require_version("Gdk", "4.0")
        from gi.repository import Gdk

        display = Gdk.Display.get_default()
        if display is None:
            return False
        display.get_clipboard().set_content(Gdk.ContentProvider.new_for_value(text))
        return True
    except Exception:  # noqa: BLE001 — no gi, no display, no service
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


def _flatpak() -> bool:
    return bool(os.environ.get("FLATPAK_ID")) or os.path.exists("/.flatpak-info")


def order(platform: str | None = None, flatpak: bool | None = None, which=shutil.which) -> list[str]:
    """The backends to try here, best first."""
    platform = platform or sys.platform
    flatpak = _flatpak() if flatpak is None else flatpak
    if platform == "darwin":
        return ["pbcopy", "osc52"]
    if flatpak:
        return ["gdk", "osc52"]
    backends = [name for name in ("wl-copy", "xclip", "xsel") if which(name)]
    return backends + ["osc52"]


def copy(text: str, platform: str | None = None, flatpak: bool | None = None,
         which=shutil.which, osc52=_osc52) -> tuple[bool, str]:
    """Copy `text`; returns (worked, backend-or-reason). Never raises."""
    if not text:
        return False, "nothing to copy"
    forced = os.environ.get("VOICEPAD_CLIPBOARD", "").strip().lower()
    candidates = [forced] if forced else order(platform, flatpak, which)
    if forced == "none":
        return False, "clipboard disabled"
    for name in candidates:
        if name == "gdk":
            if _gdk(text):
                return True, "gdk"
        elif name == "osc52":
            if osc52(text):
                return True, "osc52"
        elif name in COMMANDS:
            if _run(name, text):
                return True, name
    return False, "no clipboard tool worked"
