"""Typing a finished note into whichever window has focus.

A copy still needs a paste. Typing sends the note's characters as key events, so
a dictation can end where it was meant to: the editor, the chat box, the mail
draft. The app cannot know which window that is — the person clicks there, and
the keys arrive.

No portable way exists. macOS needs the Accessibility permission for the
terminal or System Events refuses to keystroke; X11 lets `xdotool` send keys;
a Wayland session drops synthetic input from other apps, which is why the
desktop app asks the RemoteDesktop portal instead. `type_text()` never raises:
it returns `(ok, backend-or-reason)` where the reason names the setting to fix,
so the TUI can say it and keep listening.

The text is handed over as an argv item, never spliced into a script or a shell
string, so quotes, backticks and newlines stay data. Long notes are sent in
400-character pieces, each in its own keystroke call, so a note cannot outlast a
single call's timeout.

`VOICEPAD_TYPE` forces one backend: `macos`, `quartz`, `xdotool` or `none`
(tests and users use this, as `VOICEPAD_CLIPBOARD` does for the clipboard).

On macOS the app in front is read first: if it is the terminal running the
dictation, nothing is typed — those keys would land in the app itself, where
"q" quits and space starts a recording — and the reason says to click into the
window the words belong in.
"""

import importlib.util
import os
import shutil
import subprocess
import sys

CHUNK = 400             # characters per keystroke call; a long note must finish
QUARTZ_CHUNK = 200      # unicode characters per CGEvent pair
TIMEOUT = 150           # seconds for one call; the AppleScript allows 120 inside
RETURN, TAB = 36, 48    # macOS key codes for Return and Tab

# Text travels in argv (item 1), so nothing here is ever built from the note.
# System Events needs the Accessibility permission; AppleScript's own timeout is
# reset per keystroke call so a slow app cannot hang one call forever.
MACOS_SCRIPT = """on run argv
    set theText to item 1 of argv
    set AppleScript's text item delimiters to linefeed
    set theLines to text items of theText
    with timeout of 120 seconds
        tell application "System Events"
            repeat with i from 1 to count of theLines
                set theLine to item i of theLines
                set AppleScript's text item delimiters to tab
                set theCells to text items of theLine
                set AppleScript's text item delimiters to ""
                repeat with j from 1 to count of theCells
                    set theCell to item j of theCells
                    set n to count of theCell
                    set firstChar to 1
                    repeat while firstChar ≤ n
                        set lastChar to firstChar + 399
                        if lastChar > n then set lastChar to n
                        keystroke (text firstChar thru lastChar of theCell)
                        set firstChar to lastChar + 1
                    end repeat
                    if j < (count of theCells) then key code 48
                end repeat
                if i < (count of theLines) then key code 36
            end repeat
        end tell
    end timeout
end run"""


def _run(command: list[str], timeout: float = TIMEOUT) -> tuple[int, str]:
    """One subprocess: its exit code and stderr, never an exception."""
    try:
        done = subprocess.run(command, capture_output=True, text=True,
                              errors="replace", timeout=timeout)
        return done.returncode, done.stderr or ""
    except (OSError, subprocess.SubprocessError) as e:
        return 127, str(e)


def _call(run, command: list[str], timeout: float = TIMEOUT) -> tuple[int, str]:
    """A runner supplied by a test may raise; a note still must not."""
    try:
        return run(command, timeout)
    except Exception as e:  # noqa: BLE001 — an injected tool is not trusted to be calm
        return 127, str(e)


def _chunks(text: str, size: int = CHUNK) -> list[str]:
    return [text[index:index + size] for index in range(0, len(text), size)]


def _quartz_available() -> bool:
    """PyObjC is optional: the module must import (and macOS must work) without it."""
    try:
        return (importlib.util.find_spec("Quartz") is not None
                and importlib.util.find_spec("objc") is not None)
    except (ImportError, ValueError):
        return False


def wayland(env=None) -> bool:
    """A Wayland session (including XWayland). Synthetic keystrokes via xdotool
    don't reach native Wayland windows, so typing is unavailable."""
    env = os.environ if env is None else env
    return bool(env.get("WAYLAND_DISPLAY"))


def _terminal_name() -> str:
    name = os.environ.get("TERM_PROGRAM") or ""
    if name == "Apple_Terminal":
        return "Terminal"
    return name.removesuffix(".app") or "your terminal"


# Asked of System Events, not through the injected runner: this is a read, and a
# failure to read it must not be confused with a failure to type.
FRONTMOST_SCRIPT = "tell application \"System Events\" to get name of first application process whose frontmost is true"

# A terminal in front is the one place typing must never go: the keys land in the
# TUI itself, where "q" quits and space starts a recording.
TERMINALS = {"kitty", "terminal", "iterm2", "wezterm", "alacritty", "ghostty", "hyper",
             "tabby", "warp", "termius", "rio", "mlterm", "xterm", "konsole", "tilix",
             "terminator", "gnome-terminal", "ptyxis", "cursor", "code", "visual studio code"}


def _frontmost() -> str | None:
    """The app in front, or None when that cannot be read."""
    try:
        done = subprocess.run(["osascript", "-e", FRONTMOST_SCRIPT],
                              capture_output=True, text=True, errors="replace", timeout=5)
    except (OSError, subprocess.SubprocessError):
        return None
    name = done.stdout.strip()
    return name if done.returncode == 0 and name else None


def at_terminal(frontmost: str | None = None, terminal: str | None = None) -> bool:
    """Is the window in front the terminal we are running in?

    `frontmost` is injected by the tests; None means "look". An unreadable front
    app is not the terminal, so a session that cannot be read still types.
    """
    name = _frontmost() if frontmost is None else frontmost
    if not name:
        return False
    name = name.strip().lower()
    return name in TERMINALS or name == (terminal or _terminal_name()).strip().lower()


def accessibility_reason() -> str:
    return f"System Settings > Privacy & Security > Accessibility: allow {_terminal_name()}"


def _macos_reason(stderr: str) -> str:
    """Turn osascript's refusal into the switch that fixes it."""
    low = stderr.lower()
    if "-1719" in stderr or "assistive access" in low:
        return accessibility_reason()
    if "-1743" in stderr or "apple event" in low:
        return "System Settings > Privacy & Security > Automation: allow controlling System Events"
    lines = stderr.strip().splitlines()
    return lines[-1][:200] if lines else "osascript failed"


def _macos(text: str, which, run) -> tuple[bool, str]:
    """System Events keystroke, one line at a time."""
    if not which("osascript"):
        return False, "osascript is not installed"
    for piece in _chunks(text):
        code, stderr = _call(run, ["osascript", "-e", MACOS_SCRIPT, "--", piece], TIMEOUT)
        if code != 0:
            return False, _macos_reason(stderr)
    return True, "macos"


def _quartz(text: str) -> tuple[bool, str]:
    """CGEvent with a unicode string: exact text, no keymap, one event pair a piece."""
    try:
        from Quartz import (AXIsProcessTrusted, CGEventCreateKeyboardEvent,
                            CGEventKeyboardSetUnicodeString, CGEventPost, kCGHIDEventTap)
    except Exception:  # noqa: BLE001 — PyObjC is optional
        return False, "PyObjC's Quartz is not installed"
    try:
        if not AXIsProcessTrusted():
            # Posting anyway would look like success while nothing is typed.
            return False, accessibility_reason()
        for piece in _chunks(text, QUARTZ_CHUNK):
            units = len(piece.encode("utf-16-le")) // 2
            for down in (True, False):
                event = CGEventCreateKeyboardEvent(None, 0, down)
                CGEventKeyboardSetUnicodeString(event, units, piece)
                CGEventPost(kCGHIDEventTap, event)
        return True, "quartz"
    except Exception as e:  # noqa: BLE001 — a refused event is a message, not a crash
        return False, str(e)


def _xdotool(text: str, which, run) -> tuple[bool, str]:
    if not which("xdotool"):
        return False, "xdotool is not installed (apt install xdotool)"
    for piece in _chunks(text):
        code, stderr = _call(
            run, ["xdotool", "type", "--clearmodifiers", "--delay", "3", "--", piece], TIMEOUT)
        if code != 0:
            lines = stderr.strip().splitlines()
            return False, lines[-1][:200] if lines else "xdotool failed"
    return True, "xdotool"


def order(platform: str | None = None, which=shutil.which) -> list[str]:
    """The backends to try here, best first. Empty when this session cannot take keys."""
    platform = platform or sys.platform
    if platform == "darwin":
        # Quartz is faster and exact, but only when PyObjC happens to be installed.
        return ["quartz", "macos"] if _quartz_available() else ["macos"]
    if platform.startswith("linux"):
        if wayland() or not which("xdotool"):
            return []
        return ["xdotool"]
    return []


def _missing_reason(platform: str, which, env) -> str:
    if platform.startswith("linux"):
        if wayland(env):
            return ("a Wayland session can't accept synthetic keys: use the desktop app's "
                    "paste toggle, or press c to copy and paste")
        if not which("xdotool"):
            return "xdotool is not installed (apt install xdotool)"
    return "typing keys is only wired for macOS and X11"


def type_text(text: str, platform: str | None = None, which=shutil.which,
              run=None, frontmost: str | None = None) -> tuple[bool, str]:
    """Type `text` into the focused window; returns (worked, backend-or-reason). Never raises.

    `run` is injected by the tests: it takes `(command, timeout)` and returns
    `(exit code, stderr)`, like `_run`. `frontmost` names the app in front, so a
    test never has to ask the desktop.
    """
    if not text:
        return False, "nothing to type"
    forced = os.environ.get("VOICEPAD_TYPE", "").strip().lower()
    if forced == "none":
        return False, "typing disabled"
    if (platform or sys.platform) == "darwin" and at_terminal(frontmost):
        # The keys would land in this app: "q" quits, space starts a recording.
        return False, ("the terminal has focus: click into the app you're dictating into, "
                       "then the next note is typed there")
    if forced:
        candidates = [forced]
    else:
        candidates = order(platform, which)
        if not candidates:
            return False, _missing_reason(platform or sys.platform, which, os.environ)
    # Line endings are the app's, not the file's: type what a Return would make.
    text = text.replace("\r\n", "\n").replace("\r", "\n")
    run = run or _run
    reason = "no way to type keys here"
    for name in candidates:
        if name == "macos":
            ok, detail = _macos(text, which, run)
        elif name == "quartz":
            ok, detail = _quartz(text)
        elif name == "xdotool":
            ok, detail = _xdotool(text, which, run)
        else:
            ok, detail = False, f"unknown backend {name}"
        if ok:
            return True, name
        reason = detail
    return False, reason
