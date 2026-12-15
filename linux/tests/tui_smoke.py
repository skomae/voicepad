"""Headless checks for the terminal app (`voicepad --tui`).

Textual drives itself in-process: keys are pressed, the WAV source replaces the
microphone, and the notes on disk are the assertion. No terminal, no mic.

    XDG_DATA_HOME=<fixture with voicepad/models> \
      python linux/tests/tui_smoke.py

Needs textual, numpy and sherpa-onnx (the venv from `uv pip install -e linux[tui]`).
"""

import asyncio
import os
import re
import sys
import tempfile
import time
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad.notes import NoteStore, current_text  # noqa: E402
from voicepad.tui import VoicepadApp, WAIT_IDLE_SECONDS, _wait_idle, braille_meter, copy_preview, note_placeholder, split_meter  # noqa: E402
from voicepad import autosplit, dictionary, typing as typing_module  # noqa: E402
from textual.widgets import Label, Static  # noqa: E402

FIXTURES = REPO / "web" / "dev-fixtures"
EXPECTED = "After early nightfall the yellow lamps would light up here and there the squalid quarter of the brothels."


def check(name: str, ok: bool, detail: str = ""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail and not ok else ""))
    if not ok:
        sys.exit(1)


def notes_of(data: Path) -> list[dict]:
    return NoteStore(base=data).all()


async def wait_for(pilot, predicate, timeout: float = 90.0) -> bool:
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if predicate():
            return True
        await pilot.pause(0.1)
    return False


def done_notes(data: Path) -> list[dict]:
    return [n for n in notes_of(data) if n.get("status") == "DONE"]


def fake_clipboard():
    """Put a fake `wl-copy` first on PATH; it writes what it receives to a file."""
    work = Path(tempfile.mkdtemp(prefix="vp-clip-"))
    tool = work / "wl-copy"
    tool.write_text('#!/bin/sh\ncat > "$VP_CLIP_OUT"\n')
    tool.chmod(tool.stat().st_mode | 0o100)
    out = work / "copied.txt"
    old = {"PATH": os.environ.get("PATH", ""), "out": os.environ.get("VP_CLIP_OUT"),
           "force": os.environ.get("VOICEPAD_CLIPBOARD")}
    os.environ["PATH"] = f"{work}:{old['PATH']}"
    os.environ["VP_CLIP_OUT"] = str(out)
    os.environ["VOICEPAD_CLIPBOARD"] = "wl-copy"

    def restore():
        os.environ["PATH"] = old["PATH"]
        for key, value in (("VP_CLIP_OUT", old["out"]), ("VOICEPAD_CLIPBOARD", old["force"])):
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value

    return out, restore


def make_app(fixture: str, data: Path, realtime: bool = False, copy: bool = False) -> VoicepadApp:
    """A test app with auto-copy off unless the test is about auto-copy."""
    app = VoicepadApp(feed=str(FIXTURES / fixture), realtime=realtime, record=False, data_dir=data)
    app.settings.copy_when_done = copy  # persisted to data/settings.json; on_mount re-reads it
    return app


async def scenario_basic() -> None:
    data = Path(tempfile.mkdtemp(prefix="vp-tui-basic-"))
    app = make_app("speech.wav", data)
    async with app.run_test(size=(120, 36)) as pilot:
        await pilot.pause(0.2)
        await pilot.press("space")
        ok = await wait_for(pilot, lambda: any(EXPECTED.split(",")[0] in current_text(n) for n in done_notes(data)))
        await pilot.pause(0.6)  # the list repaints on its 0.3 s tick
        notes = done_notes(data)
        check("the terminal app transcribes a fed WAV", ok and len(notes) == 1,
              f"{len(notes)} notes")
        check("the transcript is the expected sentence", EXPECTED in current_text(notes[0]),
              current_text(notes[0])[:80])
        labels = [str(w.content) for w in app.query("#notes Label").results()]
        check("the notes list shows a Today divider", any("Today" in l for l in labels), str(labels[:6]))
        check("the notes list shows the note", any("After early nightfall" in l for l in labels), str(labels[:6]))
        transcript = str(app.query_one("#selected-text", Static).content)
        check("the transcript pane shows the note under its day",
              "Today" in transcript and "After early nightfall" in transcript, transcript[:140])
        gone = await wait_for(
            pilot,
            lambda: not (NoteStore(base=data).get(notes[0]["id"]) or {}).get("audioFileName"),
            timeout=10,
        )
        check("the audio is discarded once the text exists", gone,
              str((NoteStore(base=data).get(notes[0]["id"]) or {}).get("audioFileName")))
        check("the note names no audio file at all",
              all(n.get("audioFileName") is None for n in notes_of(data)),
              str([n.get("audioFileName") for n in notes_of(data)]))
        check("no recording stays on disk", not list((data / "recordings").iterdir()),
              str([p.name for p in (data / "recordings").iterdir()]))
        check("and no WAV exists anywhere in the data dir", not list(data.rglob("*.wav")),
              str([p.name for p in data.rglob("*.wav")]))
        border = str(app.screen.styles.border)
        check("the screen border goes back to black", "0, 0, 0" in border and "255, 0, 0" not in border, border)
        out, restore = fake_clipboard()
        await pilot.press("c")
        await pilot.pause(0.3)
        check("c copies the note through the platform tool",
              out.exists() and EXPECTED in out.read_text(), out.read_text()[:60] if out.exists() else "(no file)")
        strip = str(app.query_one("#log", Static).content)
        check("the copy streams into the status strip",
              "Copied" in strip and app.query_one("#log", Static).styles.display != "none", strip)
        toasts = list(app._notifications._notifications.values())
        check("the copy shows a toast with the copied text",
              any("After early nightfall" in str(getattr(t, "message", "")) for t in toasts),
              str([(getattr(t, "title", ""), getattr(t, "message", "")) for t in toasts])[:140])
        os.environ["VOICEPAD_CLIPBOARD"] = "none"
        await pilot.press("c")
        await pilot.pause(0.2)
        check("a clipboard that cannot work does not crash the app", app.is_running)
        restore()
        await pilot.press("A")
        await pilot.pause(0.2)
        strip = str(app.query_one("#log", Static).content)
        check("A turns auto-copy on", app.settings.copy_when_done is True and "Auto-copy on" in strip, strip)
        await pilot.press("A")
        await pilot.pause(0.2)
        strip = str(app.query_one("#log", Static).content)
        check("A turns auto-copy off again",
              app.settings.copy_when_done is False and "Auto-copy off" in strip, strip)
        await pilot.press("p")
        await pilot.pause(0.5)
        pinned = NoteStore(base=data).get(notes[0]["id"])["pinned"]
        check("p pins the selected note", pinned)
        strip = str(app.query_one("#log", Static).content)
        check("pinning streams into the status strip", "Pinned" in strip, strip)
        labels = [str(w.content) for w in app.query("#notes Label").results()]
        check("the list gains a Pinned divider", any("Pinned" in l for l in labels), str(labels[:6]))


async def scenario_placeholders() -> None:
    """An empty note is only '(no speech)' once it is finished; one still
    waiting for its transcription reads '(transcribing…)'."""
    data = Path(tempfile.mkdtemp(prefix="vp-tui-notes-"))
    app = make_app("speech.wav", data)
    async with app.run_test(size=(120, 36)) as pilot:
        await pilot.pause(0.2)
        assert app.store is not None
        now = int(time.time() * 1000)
        for i, status in enumerate(("PENDING", "IN_PROGRESS", "DONE", "FAILED")):
            app.store.add({"id": f"seed-{status}", "createdAt": now + i, "status": status,
                           "revisions": []})
        app.state.mark_dirty()
        await pilot.pause(0.5)  # the list and the panes paint the seeded notes
        for status in ("PENDING", "IN_PROGRESS"):
            row = app._note_row({"id": "x", "createdAt": now, "status": status, "revisions": []})
            check(f"an empty {status} note reads (transcribing…)",
                  "(transcribing…)" in row and "(no speech)" not in row, row)
        for status in ("DONE", "FAILED"):
            row = app._note_row({"id": "x", "createdAt": now, "status": status, "revisions": []})
            check(f"an empty {status} note reads (no speech)",
                  "(no speech)" in row and "(transcribing…)" not in row, row)
        row = app._note_row({"id": "x", "createdAt": now, "status": "RECORDING", "revisions": []})
        check("an empty RECORDING note reads (listening…)", "(listening…)" in row, row)
        check("the placeholder helper covers every status",
              note_placeholder("PENDING") == "(transcribing…)"
              and note_placeholder("IN_PROGRESS") == "(transcribing…)"
              and note_placeholder("DONE") == "(no speech)"
              and note_placeholder("FAILED") == "(no speech)"
              and note_placeholder("RECORDING") == "(listening…)")
        labels = [str(w.content) for w in app.query("#notes Label").results()]
        check("the notes list says transcribing for a queued note",
              any("(transcribing…)" in l for l in labels), str(labels[:8]))
        check("the notes list reserves (no speech) for finished notes",
              any("(no speech)" in l for l in labels), str(labels[:8]))
        transcript = str(app.query_one("#selected-text", Static).content)
        check("the transcript pane says transcribing for a queued note",
              "(transcribing…)" in transcript, transcript[:300])
        check("the transcript pane reserves (no speech) for finished notes",
              "(no speech)" in transcript, transcript[:300])


class _SessionView:
    """The real session with the two pinned core signals overridden.

    The core lane defines `low_input` and `dropped_utterances` as properties,
    which a test must not assign over on the session itself; a delegating view
    supplies them whether or not the session has them yet.
    """

    def __init__(self, inner, **values):
        self._inner = inner
        self._values = values

    def __getattr__(self, name):
        if name in self._values:
            return self._values[name]
        return getattr(self._inner, name)


async def scenario_status_hints() -> None:
    """The status line says when input is very quiet and when utterances drop."""
    data = Path(tempfile.mkdtemp(prefix="vp-tui-hints-"))
    app = make_app("speech.wav", data, realtime=True)
    try:
        async with app.run_test(size=(120, 36)) as pilot:
            await pilot.pause(0.2)
            assert app.session is not None
            real = app.session
            status = str(app.query_one("#status", Static).content)
            check("the status line starts with neither hint",
                  "input very quiet" not in status and "dropped" not in status, status)
            # Idle: a quiet input is not hinted (nothing is being recorded), but
            # a non-zero dropped count is visible.
            app.session = _SessionView(real, low_input=True, dropped_utterances=0)  # type: ignore[assignment]
            await pilot.pause(0.3)
            status = str(app.query_one("#status", Static).content)
            check("a quiet input is not hinted while idle", "input very quiet" not in status, status)
            app.session = _SessionView(real, low_input=False, dropped_utterances=2)  # type: ignore[assignment]
            await pilot.pause(0.3)
            status = str(app.query_one("#status", Static).content)
            check("the dropped count shows in the status line",
                  "dropped 2 utterances (model behind)" in status, status)
            # Recording: a quiet input is a one-line warning, not a state change.
            app.session = real
            await pilot.press("space")
            await pilot.pause(0.4)
            check("the note is recording before the hint is shown", real.recording)
            app.session = _SessionView(real, low_input=True, dropped_utterances=1)  # type: ignore[assignment]
            await pilot.pause(0.3)
            status = str(app.query_one("#status", Static).content)
            check("a very quiet input shows the hint while recording",
                  "input very quiet — check input device / other apps using the mic" in status, status)
            check("a single dropped utterance reads singular",
                  "dropped 1 utterance (model behind)" in status, status)
            check("the quiet hint does not stop the recording", real.recording)
            app.session = _SessionView(real, low_input=False, dropped_utterances=0)  # type: ignore[assignment]
            await pilot.pause(0.3)
            status = str(app.query_one("#status", Static).content)
            check("the hints clear when the signals go away",
                  "input very quiet" not in status and "dropped" not in status, status)
            app.session = real
    finally:
        if app.session is not None:
            app.session.stop()


async def scenario_split() -> None:
    data = Path(tempfile.mkdtemp(prefix="vp-tui-split-"))
    app = make_app("speech2.wav", data, realtime=True)
    async with app.run_test(size=(120, 36)) as pilot:
        await pilot.pause(0.2)
        await pilot.press("space")
        app.session.auto_split = autosplit.BY_KEY["EVERY_5_MIN"]  # type: ignore[union-attr]  # a countdown that does not fire here
        await pilot.pause(0.3)
        status = str(app.query_one("#status", Static).content)
        check("the status line says Listening, never REC", "Listening" in status and "REC" not in status, status)
        check("the screen border is red while listening",
              "255, 0, 0" in str(app.screen.styles.border), str(app.screen.styles.border))
        # Split only once the note has words: an empty note is dropped by design,
        # so splitting too early starts over without leaving two notes. During a
        # recording the words live in partialText, not in revisions yet.
        spoke = await wait_for(
            pilot,
            lambda: any((n.get("partialText") or current_text(n)) for n in notes_of(data)),
            timeout=30,
        )
        before = len(notes_of(data))
        status = str(app.query_one("#status", Static).content)
        check("the meter is a braille bar",
              any(0x2800 <= ord(c) <= 0x28FF for c in status), status)
        # The countdown is a bar that empties, not only a number to read.
        check("the auto-split countdown is a bar", re.search(r"[█░]\s*\d", status) is not None, status)
        check("a fresh pause starts empty", split_meter(5, 5) == "░" * 10, split_meter(5, 5))
        check("a split that is due starts full", split_meter(0, 5) == "█" * 10, split_meter(0, 5))
        check("half a window is half full", split_meter(2.5, 5) == "█" * 5 + "░" * 5, split_meter(2.5, 5))
        check("a window that is not counting draws nothing", split_meter(3, 0) == "")
        check("the bar fills as the split nears",
              split_meter(1, 5).count("█") > split_meter(4, 5).count("█"),
              f"{split_meter(4, 5)} vs {split_meter(1, 5)}")
        check("the bar is not the level meter's braille",
              not any(0x2800 <= ord(c) <= 0x28FF for c in split_meter(2, 5)), split_meter(2, 5))
        out, restore = fake_clipboard()
        await pilot.press("c")
        await pilot.pause(0.3)
        check("c copies a note while it is still recording",
              out.exists() and bool(out.read_text().strip()), out.read_text()[:40] if out.exists() else "(no file)")
        restore()
        await pilot.press("n")
        split = spoke and await wait_for(pilot, lambda: len(notes_of(data)) > before, timeout=15)
        await wait_for(pilot, lambda: len(done_notes(data)) >= 2, timeout=60)
        notes = done_notes(data)
        check("n splits the recording into a second note", split and len(notes) >= 2, f"{len(notes)} done")
        check("both halves carry text", all(current_text(n) for n in notes),
              str([current_text(n)[:30] for n in notes]))
        gone = await wait_for(pilot, lambda: all(not n.get("audioFileName") for n in done_notes(data)), timeout=10)
        check("split notes discard their audio too", gone,
              str([n.get("audioFileName") for n in notes]))


async def scenario_speakers() -> None:
    data = Path(tempfile.mkdtemp(prefix="vp-tui-speakers-"))
    app = make_app("speech2.wav", data)
    async with app.run_test(size=(120, 36)) as pilot:
        await pilot.pause(0.2)
        await pilot.press("space")
        await wait_for(pilot, lambda: done_notes(data), timeout=90)
        text = current_text(done_notes(data)[0]) if done_notes(data) else ""
        check("one voice reads unlabelled", text and "Speaker" not in text, text[:80])
        await pilot.press("q")
    # Two speakers, separation switched on before recording.
    data = Path(tempfile.mkdtemp(prefix="vp-tui-speakers2-"))
    app = make_app("speech.wav", data)
    async with app.run_test(size=(120, 36)) as pilot:
        await pilot.pause(0.2)
        await pilot.press("s")
        await pilot.press("space")
        await wait_for(pilot, lambda: done_notes(data), timeout=90)
        check("s switches speaker separation on", app.session.separate_speakers)


async def scenario_autocopy() -> None:
    data = Path(tempfile.mkdtemp(prefix="vp-tui-auto-"))
    out, restore = fake_clipboard()
    try:
        app = make_app("speech.wav", data, copy=True)
        async with app.run_test(size=(100, 30)) as pilot:
            await pilot.pause(0.2)
            await pilot.press("space")
            done = await wait_for(pilot, lambda: done_notes(data), timeout=90)
            copied = await wait_for(
                pilot, lambda: out.exists() and "After early nightfall" in out.read_text(), timeout=10)
            check("a finished note is copied when auto-copy is on", done and copied,
                  out.read_text()[:60] if out.exists() else "(no clipboard)")
            # Auto-copy shows the same toast as a manual copy: a note that lands
            # in the clipboard with no sign of it looks like nothing happened.
            toasts = list(app._notifications._notifications.values())
            check("auto-copy raises the same toast as a manual copy",
                  len(toasts) == 1 and "After early nightfall" in str(toasts[0].message),
                  str([str(t.message) for t in toasts]))
            check("the top bar shows both delivery states",
                  "auto-copy on" in app.sub_title and "paste into app off" in app.sub_title,
                  app.sub_title)
            strip = str(app.query_one("#log", Static).content)
            check("auto-copy says so in the strip", "Copied" in strip, strip)
    finally:
        restore()


async def scenario_typing() -> None:
    """`V` pastes a finished note into the focused app — once, with the note's text."""
    data = Path(tempfile.mkdtemp(prefix="vp-tui-type-"))
    calls: list[str] = []
    real_type = typing_module.type_text
    # The keys are never sent: the backend is replaced at the module the TUI calls.
    typing_module.type_text = lambda text, *args, **kwargs: (calls.append(text) or True, "macos")
    try:
        app = make_app("speech.wav", data)
        async with app.run_test(size=(100, 30)) as pilot:
            await pilot.pause(0.2)
            await pilot.press("V")
            await pilot.pause(0.1)
            check("V turns paste-into-app on", app.settings.paste_when_done)
            check("the top bar shows paste-into-app is on",
                  "paste into app on" in app.sub_title, app.sub_title)
            strip = str(app.query_one("#log", Static).content)
            check("V says where the text will go", "click into the app" in strip, strip)
            await pilot.press("space")
            done = await wait_for(pilot, lambda: done_notes(data), timeout=90)
            typed = await wait_for(pilot, lambda: bool(calls), timeout=15)
            await pilot.pause(1.0)  # several more ticks must not type it again
            check("the finished note is typed into the app exactly once",
                  done and typed and len(calls) == 1, f"{len(calls)} calls: {calls}")
            notes = done_notes(data)
            check("the typed text is the note's text",
                  bool(notes and calls) and calls[0] == current_text(notes[0]),
                  repr(calls[0][:60]) if calls else "(no call)")
            strip = str(app.query_one("#log", Static).content)
            check("the strip says it was typed", "Typed into the app" in strip, strip)
    finally:
        typing_module.type_text = real_type


async def scenario_copy_while_listening() -> None:
    """In the conversation view while listening, c copies the note that finished."""
    data = Path(tempfile.mkdtemp(prefix="vp-tui-copylive-"))
    app = make_app("speech.wav", data, realtime=True)
    out, restore = fake_clipboard()
    try:
        async with app.run_test(size=(120, 36)) as pilot:
            await pilot.pause(0.2)
            now = int(time.time() * 1000)
            assert app.store is not None
            for i, text in enumerate(("the older note", "the note that finished last")):
                app.store.add({"id": f"seed-{i}", "createdAt": now + i, "status": "DONE",
                               "revisions": [{"id": f"r{i}", "text": text, "timestamp": now + i,
                                              "source": "TRANSCRIPTION"}]})
            await pilot.press("space")            # listening: a live note, no text yet
            await pilot.pause(0.4)
            check("the live note is recording", app.session is not None and app.session.recording)
            await pilot.press("c")
            await pilot.pause(0.4)
            copied = out.read_text() if out.exists() else ""
            check("c while listening copies the note that finished",
                  "finished last" in copied and "the older note" not in copied, copied[:60])
            strip = str(app.query_one("#log", Static).content)
            check("the copy says so in the strip", "Copied" in strip, strip)
    finally:
        restore()
        if app.session is not None:
            app.session.stop()


async def scenario_edit_note() -> None:
    """`E` edits a note in $EDITOR and offers the words the edit brought in."""
    import stat

    data = Path(tempfile.mkdtemp(prefix="vp-tui-edit-"))
    tool = Path(tempfile.mkdtemp(prefix="vp-tui-editor-")) / "fake-editor"
    tool.write_text('#!/bin/sh\nprintf "the corrected VoicePad note\\n" > "$1"\n')
    tool.chmod(tool.stat().st_mode | stat.S_IEXEC)
    saved_editor = os.environ.get("EDITOR")
    os.environ["EDITOR"] = str(tool)
    from voicepad.settings import Settings
    Settings(base=data).dictionary_enabled = True  # opt in: the offering is gated
    app = make_app("speech.wav", data)
    try:
        async with app.run_test(size=(120, 36)) as pilot:
            await pilot.pause(0.2)
            assert app.store is not None
            app.store.add({"id": "seed", "createdAt": int(time.time() * 1000), "status": "DONE",
                           "revisions": [{"id": "r0", "text": "the spoken voice pad note",
                                          "timestamp": 1, "source": "TRANSCRIPTION"}]})
            app.state.mark_dirty()
            await pilot.pause(0.3)  # the list paints the seeded note and selects it
            await pilot.press("E")
            await pilot.pause(0.5)
            note = app.store.get("seed")
            texts = [r["text"] for r in (note or {}).get("revisions", [])]
            check("the edit is saved as a revision",
                  len(texts) == 2 and texts[-1] == "the corrected VoicePad note\n", str(texts))
            revisions = (note or {}).get("revisions", [{}])
            check("the revision says it was an edit", revisions[-1].get("source") == "EDIT",
                  str(revisions[-1].get("source")))
            check("the words the edit brought in are offered",
                  app.screen.__class__.__name__ == "_SaveWordsScreen", app.screen.__class__.__name__)
            await pilot.press("y")
            await pilot.pause(0.4)
            rules = (data / "dictionary.txt").read_text() if (data / "dictionary.txt").exists() else ""
            check("yes adds them to dictionary.txt",
                  "VoicePad" in rules and "corrected" in rules, rules)
            # A word rule fixes the casing of that word, not a phrase around it.
            check("the dictionary applies them now",
                  dictionary.apply("the Voicepad note") == "the VoicePad note",
                  dictionary.apply("the Voicepad note"))
    finally:
        if saved_editor is None:
            os.environ.pop("EDITOR", None)
        else:
            os.environ["EDITOR"] = saved_editor


async def scenario_edit_note_dictionary_off() -> None:
    """With the dictionary off, `E` still edits — it just offers no dictionary words."""
    import stat

    data = Path(tempfile.mkdtemp(prefix="vp-tui-dictoff-"))
    tool = Path(tempfile.mkdtemp(prefix="vp-tui-editor3-")) / "fake-editor"
    tool.write_text('#!/bin/sh\nprintf "the corrected VoicePad note\\n" > "$1"\n')
    tool.chmod(tool.stat().st_mode | stat.S_IEXEC)
    saved_editor = os.environ.get("EDITOR")
    os.environ["EDITOR"] = str(tool)
    app = make_app("speech.wav", data)
    try:
        async with app.run_test(size=(120, 36)) as pilot:
            await pilot.pause(0.2)
            assert app.store is not None
            app.store.add({"id": "seed", "createdAt": int(time.time() * 1000), "status": "DONE",
                           "revisions": [{"id": "r0", "text": "the spoken voice pad note",
                                          "timestamp": 1, "source": "TRANSCRIPTION"}]})
            app.state.mark_dirty()
            await pilot.pause(0.3)
            await pilot.press("E")
            await pilot.pause(0.5)
            note = app.store.get("seed")
            texts = [r["text"] for r in (note or {}).get("revisions", [])]
            check("the edit is still saved as a revision",
                  len(texts) == 2 and texts[-1] == "the corrected VoicePad note\n", str(texts))
            check("the dictionary is off by default",
                  app.screen.__class__.__name__ != "_SaveWordsScreen",
                  app.screen.__class__.__name__)
            check("no dictionary.txt is written when off", not (data / "dictionary.txt").exists())
            app.action_edit_dictionary()
            await pilot.pause(0.1)
            strip = str(app.query_one("#log", Static).content)
            check("editing the dictionary says it is off", "Dictionary is off" in strip, strip)
    finally:
        if saved_editor is None:
            os.environ.pop("EDITOR", None)
        else:
            os.environ["EDITOR"] = saved_editor


async def scenario_edit_while_listening() -> None:
    """`E` on the live note splits it, edits the finished text, and copies it back."""
    import stat

    data = Path(tempfile.mkdtemp(prefix="vp-tui-editlive-"))
    tool = Path(tempfile.mkdtemp(prefix="vp-tui-editor2-")) / "fake-editor"
    tool.write_text('#!/bin/sh\nprintf "the corrected VoicePad note\\n" > "$1"\n')
    tool.chmod(tool.stat().st_mode | stat.S_IEXEC)
    saved_editor = os.environ.get("EDITOR")
    os.environ["EDITOR"] = str(tool)
    # A pause in the middle, so a sentence is committed while the mic is still
    # open — the fixture on its own is one unbroken sentence and only commits
    # at the very end.
    import wave

    import numpy as np

    from voicepad.notes import read_wav

    speech = read_wav(FIXTURES / "speech.wav")
    cut = 3 * 16000
    mixed = np.concatenate([speech[:cut], np.zeros(int(1.2 * 16000), np.float32), speech[cut:],
                            # The feed is paced in real time and the note stops when
                            # the file ends; a slow run must not reach that end
                            # between the E press and the check right after it.
                            np.zeros(int(8 * 16000), np.float32)])
    paused = data / "paused.wav"
    with wave.open(str(paused), "wb") as handle:
        handle.setnchannels(1)
        handle.setsampwidth(2)
        handle.setframerate(16000)
        handle.writeframes((np.clip(mixed, -1.0, 1.0) * 32767).astype("<i2").tobytes())
    app = VoicepadApp(feed=str(paused), realtime=True, record=False, data_dir=data)
    app.settings.copy_when_done = True
    # Every copy is appended, because auto-copy keeps writing the same file as
    # the next note finishes and would hide the edited text.
    work = Path(tempfile.mkdtemp(prefix="vp-tui-clip-"))
    log = work / "copies.log"
    tool2 = work / "wl-copy"
    tool2.write_text('#!/bin/sh\ncat >> "$VP_CLIP_LOG"\n')
    tool2.chmod(tool2.stat().st_mode | stat.S_IEXEC)
    saved = {"PATH": os.environ.get("PATH"), "VP_CLIP_LOG": os.environ.get("VP_CLIP_LOG"),
             "VOICEPAD_CLIPBOARD": os.environ.get("VOICEPAD_CLIPBOARD")}
    os.environ["PATH"] = f"{work}:{os.environ.get('PATH', '')}"
    os.environ["VP_CLIP_LOG"] = str(log)
    os.environ["VOICEPAD_CLIPBOARD"] = "wl-copy"

    def restore():
        for key, value in saved.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value
    try:
        async with app.run_test(size=(120, 36)) as pilot:
            await pilot.pause(0.2)
            await pilot.press("space")            # listening: the live note fills in
            await pilot.pause(0.3)
            check("the live note is recording", app.session is not None and app.session.recording)
            live_id = app.session.current_note if app.session is not None else None
            started = await wait_for(
                pilot, lambda: any((n.get("partialText") or current_text(n)) for n in notes_of(data)),
                timeout=30)
            check("the live note has words to edit", started)
            check("still listening when the edit starts",
                  app.session is not None and app.session.recording
                  and app.session.current_note == live_id,
                  f"{live_id} -> {app.session.current_note if app.session else None}")
            await pilot.press("E")
            await pilot.pause(0.6)
            check("editing the live note split it",
                  app.session.current_note != live_id, f"{live_id} -> {app.session.current_note}")
            check("listening carried on into the next note",
                  app.session is not None and app.session.recording)
            edited = next((n for n in notes_of(data) if n["id"] == live_id), None)
            revisions = (edited or {}).get("revisions", [])
            check("the edited text is the note's last revision",
                  revisions and revisions[-1]["text"] == "the corrected VoicePad note\n",
                  str([r["text"] for r in revisions]))
            check("the note is marked as corrected", bool((edited or {}).get("editedAt")),
                  str((edited or {}).get("editedAt")))
            copied = await wait_for(pilot, lambda: log.exists() and "corrected VoicePad" in log.read_text(),
                                    timeout=10)
            check("auto-copy copied the edited text", copied,
                  log.read_text()[:80] if log.exists() else "(nothing)")
            # The transcript that was still on its way must not overwrite the edit.
            await wait_for(pilot, lambda: any(n.get("status") == "DONE" and n["id"] == live_id
                                              for n in notes_of(data)), timeout=60)
            await pilot.pause(0.4)
            final = next((n for n in notes_of(data) if n["id"] == live_id), None)
            check("the correction survives the transcription",
                  final is not None and current_text(final) == "the corrected VoicePad note\n",
                  current_text(final or {})[:60])
    finally:
        restore()
        if saved_editor is None:
            os.environ.pop("EDITOR", None)
        else:
            os.environ["EDITOR"] = saved_editor
        if app.session is not None:
            app.session.stop()


async def scenario_split_timing() -> None:
    """`T` asks for the pause that starts a new note, and remembers the answer."""
    from voicepad.settings import Settings

    data = Path(tempfile.mkdtemp(prefix="vp-tui-timing-"))
    app = make_app("speech.wav", data)
    async with app.run_test(size=(120, 36)) as pilot:
        await pilot.pause(0.2)
        await pilot.press("T")
        await pilot.pause(0.2)
        check("T opens the split-timing prompt",
              app.screen.__class__.__name__ == "_SplitScreen", app.screen.__class__.__name__)
        await pilot.press("7")
        await pilot.press("enter")
        await pilot.pause(0.3)
        check("the split length is applied", app.session.auto_split.silence_seconds == 7,
              str(app.session.auto_split))
        check("the split length is remembered",
              Settings(base=data).auto_split.silence_seconds == 7,
              str(Settings(base=data).auto_split))
        # The countdown only runs while listening; what is on screen now is the rule.
        check("the rule is the custom one", app.session.auto_split.key == autosplit.CUSTOM
              and app.session.auto_split.badge == "7s", str(app.session.auto_split))
        # A typo says so and leaves the rule alone.
        await pilot.press("T")
        await pilot.pause(0.2)
        await pilot.press("x")
        await pilot.press("enter")
        await pilot.pause(0.3)
        check("a non-number leaves the rule alone", app.session.auto_split.silence_seconds == 7,
              str(app.session.auto_split))
        strip = str(app.query_one("#log", Static).content)
        check("a non-number says why", "whole number" in strip, strip)


async def scenario_lower_guard() -> None:
    """The four risky keys want Shift: a stray lowercase a, v, t or e must do
    nothing at all — no toggle, no prompt, no editor."""
    import stat

    data = Path(tempfile.mkdtemp(prefix="vp-tui-guard-"))
    work = Path(tempfile.mkdtemp(prefix="vp-tui-guard-editor-"))
    marker = work / "editor-ran"
    tool = work / "fake-editor"
    tool.write_text(f'#!/bin/sh\ntouch "{marker}"\nprintf "edited by accident\\n" > "$1"\n')
    tool.chmod(tool.stat().st_mode | stat.S_IEXEC)
    saved_editor = os.environ.get("EDITOR")
    os.environ["EDITOR"] = str(tool)
    app = make_app("speech.wav", data)
    try:
        async with app.run_test(size=(120, 36)) as pilot:
            await pilot.pause(0.2)
            assert app.store is not None
            app.store.add({"id": "seed", "createdAt": int(time.time() * 1000), "status": "DONE",
                           "revisions": [{"id": "r0", "text": "the spoken voice pad note",
                                          "timestamp": 1, "source": "TRANSCRIPTION"}]})
            app.state.mark_dirty()
            await pilot.pause(0.3)  # the list paints the seeded note and selects it
            for key in ("a", "v", "t", "e"):
                await pilot.press(key)
            await pilot.pause(0.3)
            check("lowercase a does not toggle auto-copy", app.settings.copy_when_done is False)
            check("lowercase v does not toggle paste-into-app", app.settings.paste_when_done is False)
            strip = str(app.query_one("#log", Static).content)
            check("the lowercase keys say nothing in the strip",
                  "Auto-copy" not in strip and "Paste into app" not in strip, strip)
            check("lowercase t does not open the split-timing prompt",
                  app.screen.__class__.__name__ != "_SplitScreen", app.screen.__class__.__name__)
            check("lowercase e does not run the editor", not marker.exists())
            note = app.store.get("seed")
            check("lowercase e leaves the note alone",
                  len((note or {}).get("revisions", [])) == 1,
                  str([r["text"] for r in (note or {}).get("revisions", [])]))
            # The capitals still work, and the top bar shows both states at once.
            await pilot.press("A")
            await pilot.press("V")
            await pilot.pause(0.2)
            check("A and V still toggle their settings",
                  app.settings.copy_when_done is True and app.settings.paste_when_done is True)
            check("the top bar shows both states on",
                  "auto-copy on" in app.sub_title and "paste into app on" in app.sub_title,
                  app.sub_title)
    finally:
        if saved_editor is None:
            os.environ.pop("EDITOR", None)
        else:
            os.environ["EDITOR"] = saved_editor


async def scenario_settings() -> None:
    """`S` opens the settings: what is kept, and the final pass's model row."""
    from voicepad.settings import Settings

    data = Path(tempfile.mkdtemp(prefix="vp-tui-settings-"))
    app = make_app("speech.wav", data)
    async with app.run_test(size=(120, 36)) as pilot:
        await pilot.pause(0.2)
        await pilot.press("S")
        await pilot.pause(0.3)
        check("S opens the settings screen",
              app.screen.__class__.__name__ == "_SettingsScreen", app.screen.__class__.__name__)
        rows = " ".join(str(w.content) for w in
                        list(app.screen.query(Static).results()) + list(app.screen.query(Label).results()))
        check("the settings say the audio is held in memory", "held in memory" in rows, rows[:200])
        check("the settings say a crash loses the recording", "crash loses" in rows, rows[:200])
        check("the download row offers the final pass model",
              "Download the final pass model (~937 MB)" in rows, rows[:300])
        check("the final pass starts off", app.settings.final_pass is False)
        # The row itself is the action: enter on the highlighted row.
        await pilot.press("enter")
        await pilot.pause(0.3)
        check("the final-pass row toggles it",
              app.settings.final_pass is True and app.session is not None
              and app.session.final_pass is True, str(app.settings.final_pass))
        check("the setting is written for the next run", Settings(base=data).final_pass is True)
        await pilot.press("S")
        await pilot.pause(0.3)
        row = str(app.screen.query_one("#final-pass Label", Label).content)
        check("the row now reads on", "[green]on[/]" in row, row)
        await pilot.press("f")
        await pilot.pause(0.3)
        check("f turns the final pass off again",
              app.settings.final_pass is False and app.session is not None
              and app.session.final_pass is False, str(app.settings.final_pass))
        check("and that is written too", Settings(base=data).final_pass is False)
        # The prefilter toggle (`r` in the modal, since `p` is pin in the main view).
        await pilot.press("S")
        await pilot.pause(0.3)
        row = str(app.screen.query_one("#prefilter Label", Label).content)
        check("the prefilter row starts on",
              "Prefilter" in row and "[green]on[/]" in row, row)
        check("prefilter starts on in settings", app.settings.audio_prefilter is True)
        await pilot.press("r")
        await pilot.pause(0.3)
        check("r turns the prefilter off",
              app.settings.audio_prefilter is False and app.session is not None
              and app.session.audio_prefilter is False
              and app.session.vad_threshold == 0.5,
              str(app.settings.audio_prefilter))
        check("and the prefilter off is written",
              Settings(base=data).audio_prefilter is False)
        await pilot.press("S")
        await pilot.pause(0.3)
        row = str(app.screen.query_one("#prefilter Label", Label).content)
        check("the prefilter row now reads off", "[dim]off[/]" in row, row)
        await pilot.press("down")
        await pilot.pause(0.1)
        await pilot.press("enter")
        await pilot.pause(0.3)
        check("the prefilter row toggles it back on",
              app.settings.audio_prefilter is True and app.session is not None
              and app.session.audio_prefilter is True
              and app.session.vad_threshold == 0.65,
              str(app.settings.audio_prefilter))
        check("and that is written too", Settings(base=data).audio_prefilter is True)


async def scenario_search_and_help() -> None:
    data = Path(tempfile.mkdtemp(prefix="vp-tui-ui-"))
    app = make_app("speech.wav", data)
    async with app.run_test(size=(100, 30)) as pilot:
        await pilot.pause(0.2)
        await pilot.press("space")
        await wait_for(pilot, lambda: done_notes(data), timeout=90)
        await pilot.press("slash")
        await pilot.pause(0.1)
        check("the search box opens", app.query_one("#search").styles.display != "none")
        await pilot.press("z", "z", "z")
        await pilot.pause(0.3)
        labels = [str(w.content) for w in app.query("#notes Label").results()]
        check("a search with no match empties the list", not any("After early nightfall" in l for l in labels))
        await pilot.press("escape")
        await pilot.pause(0.3)
        labels = [str(w.content) for w in app.query("#notes Label").results()]
        check("escape restores the list", any("After early nightfall" in l for l in labels))
        screenshot = app.export_screenshot(title="VoicePad TUI")
        shot = Path(tempfile.mkdtemp(prefix="vp-tui-shot-")) / "voicepad-tui.svg"
        shot.write_text(screenshot)
        print(f"screenshot: {shot}")


async def main():
    check("a full level fills the meter", braille_meter(1.0) == "⣿" * 12, braille_meter(1.0))
    check("silence leaves it blank", braille_meter(0.0).strip() == "", repr(braille_meter(0.0)))
    check("half a level fills half", braille_meter(0.5).count("⣿") == 6, braille_meter(0.5))
    check("the copy preview is one short line",
          copy_preview("a\nb  c") == "a b c" and len(copy_preview("x" * 400)) == 140,
          copy_preview("a\nb  c"))
    rule = autosplit.BY_KEY["SILENCE_3S"]
    rate = 16000
    remaining = rule.seconds_until_split(0, 3 * rate, False, rate, rate) or 0.0
    check("a silence rule counts down the pause", abs(remaining - 1.0) < 0.01, str(remaining))
    check("the countdown stops while a voice is heard",
          rule.seconds_until_split(0, 3 * rate, True, rate, rate) is None)
    check("nothing said yet, no countdown",
          rule.seconds_until_split(0, 3 * rate, False, None, rate) is None)
    calls = []

    class _TimedSession:
        def wait_idle(self, timeout=None):
            calls.append(timeout)
            return False

    class _OldSession:
        def wait_idle(self, polish=True):  # a session before the timed wait
            calls.append(("old", polish))

    check("quit waits for queued text with a bounded timeout",
          _wait_idle(_TimedSession()) is False and calls == [2.0], str(calls))
    check("the quit wait timeout is a couple of seconds",
          WAIT_IDLE_SECONDS == 2.0, str(WAIT_IDLE_SECONDS))
    calls.clear()
    check("a session without the timed wait still gets its old call",
          _wait_idle(_OldSession()) is True and calls == [("old", True)], str(calls))
    await scenario_basic()
    await scenario_autocopy()
    await scenario_typing()
    await scenario_split()
    await scenario_placeholders()
    await scenario_status_hints()
    await scenario_speakers()
    await scenario_copy_while_listening()
    await scenario_edit_while_listening()
    await scenario_edit_note_dictionary_off()
    await scenario_edit_note()
    await scenario_split_timing()
    await scenario_lower_guard()
    await scenario_settings()
    await scenario_search_and_help()
    print("tui smoke test passed")


if __name__ == "__main__":
    asyncio.run(main())
