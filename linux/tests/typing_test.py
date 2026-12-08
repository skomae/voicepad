"""Checks for the typing backends — no desktop, no keystrokes, no permission prompt.

    python linux/tests/typing_test.py

`run` is always a fake: nothing here starts osascript or xdotool, so the machine
stays untouched.
"""

import os
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad import typing  # noqa: E402


def check(name, ok, detail=""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail and not ok else ""))
    if not ok:
        sys.exit(1)


def fake_run(code=0, stderr=""):
    """A stand-in for `typing._run`: records commands, answers with a fixed result."""
    calls = []

    def run(command, timeout=None):
        calls.append((command, timeout))
        return code, stderr

    return calls, run


def main():
    # The ambient session decides half of this, so settle it before asking: a
    # Wayland-only shell (or the Flatpak) would take the xdotool backend away.
    old_type, old_display, old_wayland = (os.environ.get("VOICEPAD_TYPE"),
                                          os.environ.get("DISPLAY"),
                                          os.environ.get("WAYLAND_DISPLAY"))
    os.environ.pop("VOICEPAD_TYPE", None)
    os.environ.pop("WAYLAND_DISPLAY", None)
    os.environ["DISPLAY"] = ":0"

    any_tool = lambda name: "/usr/bin/" + name  # noqa: E731
    expected = ["quartz", "macos"] if typing._quartz_available() else ["macos"]
    check("macOS types through osascript (Quartz when PyObjC is there)",
          typing.order("darwin", which=any_tool) == expected, str(typing.order("darwin", which=any_tool)))
    check("Linux types through xdotool",
          typing.order("linux", which=any_tool) == ["xdotool"])

    note = "hello ✓\nsecond line"
    os.environ["VOICEPAD_TYPE"] = "macos"
    calls, run = fake_run()
    ok, how = typing.type_text(note, platform="darwin", frontmost="TextEdit", which=any_tool, run=run)
    check("osascript types the note", ok and how == "macos", f"{ok} {how}")
    command = calls[0][0] if calls else []
    check("the text is one argv item after --",
          command[:4] == ["osascript", "-e", typing.MACOS_SCRIPT, "--"]
          and len(command) == 5 and command[4] == note, str(command[:4]))
    check("the note is never inside the script source",
          "hello" not in typing.MACOS_SCRIPT and "second line" not in typing.MACOS_SCRIPT)
    check("lines become keystrokes, newline becomes Return",
          "linefeed" in typing.MACOS_SCRIPT
          and "keystroke (text firstChar thru lastChar of theCell)" in typing.MACOS_SCRIPT
          and "if i < (count of theLines) then key code 36" in typing.MACOS_SCRIPT)
    check("tabs become Tab", "text item delimiters to tab" in typing.MACOS_SCRIPT
          and "if j < (count of theCells) then key code 48" in typing.MACOS_SCRIPT)

    long_note = "abcde" * 200
    calls, run = fake_run()
    ok, how = typing.type_text(long_note, platform="darwin", frontmost="TextEdit", which=any_tool, run=run)
    pieces = [command[4] for command, _ in calls]
    check("a long note is chunked", ok and len(calls) == 3
          and max(len(piece) for piece in pieces) <= typing.CHUNK,
          f"{len(calls)} calls, lengths {[len(piece) for piece in pieces]}")
    check("the chunks are the note, in order",
          "".join(pieces) == long_note and all(command[:4] == ["osascript", "-e", typing.MACOS_SCRIPT, "--"]
                                                for command, _ in calls))

    calls, run = fake_run(code=1, stderr="osascript is not allowed assistive access. (-1719)")
    ok, why = typing.type_text("x", platform="darwin", frontmost="TextEdit", which=any_tool, run=run)
    check("the Accessibility refusal names the setting",
          not ok and "System Settings > Privacy & Security > Accessibility" in why, why)

    calls, run = fake_run(code=1, stderr="Not authorized to send Apple events to System Events. (-1743)")
    ok, why = typing.type_text("x", platform="darwin", frontmost="TextEdit", which=any_tool, run=run)
    check("the Automation refusal names the setting",
          not ok and "Automation" in why and "System Events" in why, why)

    calls, run = fake_run(code=1, stderr="quota exceeded")
    ok, why = typing.type_text("x", platform="darwin", frontmost="TextEdit", which=any_tool, run=run)
    check("a failing backend is reported, not raised", not ok and why == "quota exceeded", why)

    def exploding(command, timeout=None):
        raise OSError("no fork left")

    ok, why = typing.type_text("x", platform="darwin", frontmost="TextEdit", which=any_tool, run=exploding)
    check("a backend that raises is reported, not raised", not ok and "no fork left" in why, why)

    os.environ["VOICEPAD_TYPE"] = "xdotool"
    calls, run = fake_run()
    ok, how = typing.type_text("hi\nthere", platform="linux", which=any_tool, run=run)
    command = calls[0][0] if calls else []
    check("xdotool types the note", ok and how == "xdotool", f"{ok} {how}")
    check("xdotool gets --clearmodifiers and -- before the text",
          command[:6] == ["xdotool", "type", "--clearmodifiers", "--delay", "3", "--"]
          and len(command) == 7 and command[6] == "hi\nthere", str(command))

    os.environ["VOICEPAD_TYPE"] = "none"
    ok, how = typing.type_text("x", platform="darwin", frontmost="TextEdit", which=any_tool, run=fake_run()[1])
    check("disabled typing is honest about it", not ok and how == "typing disabled", how)

    os.environ.pop("VOICEPAD_TYPE", None)
    os.environ["WAYLAND_DISPLAY"] = "wayland-0"
    os.environ.pop("DISPLAY", None)
    calls, run = fake_run()
    ok, why = typing.type_text("x", platform="linux", which=any_tool, run=run)
    check("Wayland without X11 says so and sends nothing",
          not ok and "Wayland" in why and "paste" in why and not calls, why)

    os.environ["DISPLAY"] = ":0"
    calls, run = fake_run()
    ok, why = typing.type_text("x", platform="linux", which=lambda name: None, run=run)
    check("X11 without xdotool says to install it", not ok and "xdotool" in why, why)

    if not typing._quartz_available():
        os.environ["VOICEPAD_TYPE"] = "quartz"
        ok, why = typing.type_text("x", platform="darwin", frontmost="TextEdit", which=any_tool, run=fake_run()[1])
        check("a missing PyObjC is a reason, not an import error",
              not ok and "PyObjC" in why, why)

    check("the terminal in front is recognised as the terminal",
          typing.at_terminal("kitty") and typing.at_terminal("Terminal")
          and typing.at_terminal("iTerm2"))
    check("another app in front is not the terminal",
          not typing.at_terminal("TextEdit") and not typing.at_terminal("Firefox"))
    check("an unreadable front app never blocks typing", not typing.at_terminal(""))

    os.environ["VOICEPAD_TYPE"] = "macos"
    calls, run = fake_run()
    ok, why = typing.type_text("x", platform="darwin", frontmost="kitty",
                               which=any_tool, run=run)
    check("typing refuses to land in the terminal itself",
          not ok and "click into the app" in why and not calls, why)

    check("importing the typing backends never needs gi", "gi" not in sys.modules)

    for key, value in (("VOICEPAD_TYPE", old_type), ("DISPLAY", old_display),
                       ("WAYLAND_DISPLAY", old_wayland)):
        if value is None:
            os.environ.pop(key, None)
        else:
            os.environ[key] = value
    print("typing test passed")


if __name__ == "__main__":
    main()
