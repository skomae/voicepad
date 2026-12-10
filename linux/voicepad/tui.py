"""The terminal app (Textual): the GTK window's flow, in a TTY.

It is a view over the same `session.Session` the desktop app uses — same VAD,
same auto-split rules, same live preview, same notes file — so a fix in the
pipeline lands here too. Only the UI and the microphone source are different:

    voicepad --tui                 # listen from the microphone
    voicepad --tui --feed memo.wav # play a WAV into the app, no microphone

Keys: space listen/stop, n split, c copy, A auto-copy, V paste into app, T
split after…, E edit, p pin, s speakers, r transcribe again, / search, q quit.
The four keys with unintended consequences are capitals, so a stray lowercase
press cannot fire them. Callbacks arrive on the ASR and microphone threads, so
they only write to `_State`; a timer paints it on the UI thread.
"""

import textwrap
import threading
import time
from pathlib import Path

import numpy as np
from rich.markup import escape
from rich.text import Text
from textual.app import App, ComposeResult
from textual.binding import Binding
from textual.containers import Horizontal, Vertical, VerticalScroll
from textual.css.query import NoMatches
from textual.screen import ModalScreen
from textual.widgets import Footer, Header, Input, Label, ListItem, ListView, Static

from . import SAMPLE_RATE, autosplit, clipboard, dates, dictionary, editor, models, paths
from . import typing as typing_text
from .mic import open_source
from .notes import DONE, FAILED, IN_PROGRESS, PENDING, RECORDING, NoteStore, current_text, now_ms
from .session import PREVIEW_SECONDS, Listener, Session
from .settings import Settings

from collections import deque

LEVEL_CELLS = 12
METER_CELLS = 12

# A braille cell is two columns of four dots; the level right now becomes a bar
# of full cells with a partial one at the edge (⣿, ⣇, ⣄, ⣀).
_BRAILLE_LEFT = (0x00, 0x40, 0x44, 0x46, 0x47)   # dots 7, 3, 2, 1 (bottom up)
_BRAILLE_RIGHT = (0x00, 0x80, 0xA0, 0xB0, 0xB8)  # dots 8, 6, 5, 4 (bottom up)


def braille_meter(level: float, cells: int = METER_CELLS) -> str:
    """The instantaneous level: a bar of braille cells, the last one partial."""
    dots = max(0.0, min(1.0, level)) * cells * 4
    out = []
    for cell in range(cells):
        height = max(0, min(4, int(round(dots - cell * 4))))
        mask = _BRAILLE_LEFT[height] | _BRAILLE_RIGHT[height]
        out.append(chr(0x2800 + mask) if mask else " ")
    return "".join(out)


SPLIT_CELLS = 10


def split_meter(remaining: float, total: float, cells: int = SPLIT_CELLS) -> str:
    """The pause accumulating: blocks that fill until the note splits.

    Blocks, not braille, because the level meter beside it is braille and two
    bars of the same shape read as one. Silence fills this; speech empties it.
    """
    if total <= 0:
        return ""
    done = max(0.0, min(1.0, 1.0 - remaining / total))
    filled = int(round(done * cells))
    return "█" * filled + "░" * (cells - filled)


def copy_preview(text: str, limit: int = 140) -> str:
    """One line of the copied text, short enough for a toast."""
    flat = " ".join(text.split())
    return flat if len(flat) <= limit else flat[: limit - 1] + "…"


class _SplitScreen(ModalScreen[str | None]):
    """Asks how long a pause has to be before a new note starts.

    Returns what was typed (the app validates it) or None when dismissed.
    """

    BINDINGS = [Binding("escape", "cancel", "Cancel", show=False)]

    def compose(self) -> ComposeResult:
        yield Vertical(
            Static("Start a new note after how many seconds of silence? (1–3600)"),
            Input(placeholder=str(autosplit.DEFAULT_CUSTOM_SECONDS), id="seconds"),
            id="split-prompt",
        )

    def on_mount(self) -> None:
        self.query_one("#seconds", Input).focus()

    def on_input_submitted(self, event: Input.Submitted) -> None:
        self.dismiss(event.value)

    def action_cancel(self) -> None:
        self.dismiss(None)


class _SaveWordsScreen(ModalScreen[list[str] | None]):
    """Offers the words an edit brought in, the way the phone app does.

    Returns them to be added to the dictionary, or None to leave it alone.
    """

    BINDINGS = [Binding("escape", "skip", "Skip", show=False),
                Binding("n", "skip", "Skip", show=False),
                Binding("y", "save", "Add", show=False),
                Binding("enter", "save", "Add", show=False)]

    def __init__(self, words: list[str]):
        super().__init__()
        self.words = words

    def compose(self) -> ComposeResult:
        yield Vertical(
            Static("Your edit brought in words the dictionary does not know:"),
            Static(", ".join(self.words)),
            Static("[bold]y[/] adds them to dictionary.txt · [bold]n[/] leaves it alone"),
            id="save-words",
        )

    def action_save(self) -> None:
        self.dismiss(self.words)

    def action_skip(self) -> None:
        self.dismiss(None)


class _State:
    """What the callbacks know; read by the UI timer, written by worker threads."""

    def __init__(self):
        self._lock = threading.Lock()
        self.level = 0.0
        self.speaking = False
        self.preview = ""
        self.preview_note: str | None = None
        self.engine_message = ""
        self.engine_ready = False
        self.error = ""
        self.changed = False
        self.dirty = True
        self._finished: deque[tuple[str, str]] = deque()  # notes with text, for auto-copy

    def update(self, **fields):
        with self._lock:
            for key, value in fields.items():
                setattr(self, key, value)
            self.changed = True

    def snapshot(self) -> dict:
        with self._lock:
            data = {k: getattr(self, k) for k in
                    ("level", "speaking", "preview", "preview_note", "engine_message",
                     "engine_ready", "error")}
            self.changed = False
            return data

    def take_dirty(self) -> bool:
        with self._lock:
            dirty, self.dirty = self.dirty, False
            return dirty

    def mark_dirty(self):
        with self._lock:
            self.dirty = True

    def note_finished(self, note_id: str, text: str):
        """Hand a finished note to the UI thread (the callback may be a worker)."""
        with self._lock:
            self._finished.append((note_id, text))

    def take_finished(self) -> tuple[str, str] | None:
        with self._lock:
            return self._finished.popleft() if self._finished else None


class NotesList(ListView):
    """The notes pane. Arrow keys mean the user is browsing (stop following the
    recording); programmatic rebuilds do not."""

    def on_key(self, event):
        if event.key in ("up", "down", "home", "end", "pageup", "pagedown", "j", "k"):
            app = self.app
            if isinstance(app, VoicepadApp):
                app.following = False


class TuiListener(Listener):
    def __init__(self, state: _State):
        self.state = state

    def on_level(self, level, speech):
        self.state.update(level=level, speaking=speech)

    def on_preview(self, note_id, text):
        self.state.update(preview=text, preview_note=note_id)

    def on_segment(self, note_id, text, full_text=None):
        self.state.update(preview="", preview_note=None)
        self.state.mark_dirty()

    def on_note_finished(self, note_id, text):
        self.state.update(preview="", preview_note=None)
        self.state.mark_dirty()
        self.state.note_finished(note_id, text)

    def on_note_changed(self, note_id):
        self.state.mark_dirty()

    def on_note_started(self, note_id):
        self.state.mark_dirty()

    def on_engine_state(self, state, progress, message):
        if state == "ready":
            self.state.update(engine_message="", engine_ready=True)
        elif state == "error":
            self.state.update(engine_message=message, error=message, engine_ready=False)
        else:
            self.state.update(engine_message=message, engine_ready=False)
        self.state.mark_dirty()


class VoicepadApp(App):
    TITLE = "VoicePad"
    SUB_TITLE = "on-device voice notes"
    CSS = """
    Screen { background: $surface; border: round black; }
    #body { height: 1fr; }
    #sidebar { width: 42%; border-right: solid $primary-darken-2; }
    #search { display: none; margin: 0; }
    #notes { height: 1fr; background: $surface; }
    #notes ListItem Label { width: 1fr; text-wrap: nowrap; text-overflow: ellipsis; }
    #main { width: 1fr; padding: 1 2; }
    #chat { height: 1fr; }
    #chat-body { width: 1fr; }
    #detail { height: 1fr; display: none; }
    #status { height: 1; color: $text-muted; }
    #log { height: auto; max-height: 3; padding: 0 2; display: none; color: $text-muted; }
    #title { height: auto; text-style: bold; padding-top: 1; }
    #note { height: 1fr; overflow-y: auto; }
    #preview { height: auto; text-style: italic; color: $text-muted; }
    .divider { color: $text-muted; text-style: bold; background: $surface; }
    .empty { color: $text-muted; }
    """
    BINDINGS = [
        Binding("space", "toggle_record", "Listen"),
        Binding("n", "split", "Split"),
        Binding("c", "copy_note", "Copy"),
        # The four keys that can have unintended consequences are capitals:
        # auto-copy, pasting into the focused app, the split timing and the
        # editor must not fire from a stray lowercase press.
        Binding("A", "toggle_autocopy", "Auto-copy"),
        Binding("V", "toggle_type", "Paste into app"),
        Binding("T", "split_timing", "Split after…"),
        Binding("E", "edit_note", "Edit"),
        Binding("p", "pin_note", "Pin"),
        Binding("s", "toggle_speakers", "Speakers"),
        Binding("r", "retranscribe", "Again"),
        Binding("slash", "search", "Search"),
        Binding("escape", "close_search", show=False),
        Binding("q", "quit", "Quit"),
    ]

    def __init__(self, feed: str | None = None, realtime: bool = True,
                 record: bool = True, data_dir: Path | None = None):
        super().__init__()
        self.feed = feed
        self.realtime = realtime
        self.record_on_mount = record
        self.data_root = data_dir
        self.state = _State()
        self.listener = TuiListener(self.state)
        self.store: NoteStore | None = None
        self.settings = Settings(base=self.data_root)
        self.session: Session | None = None
        self.source = None
        self._selected: str | None = None
        self._rows: list[str | None] = []
        self._filter = ""
        self._rec_started: float | None = None
        self._last_list = 0.0
        self._last_status = ""
        self._last_note_paint = 0.0
        self._last_note_id: str | None = None
        self._log: list[tuple[float, str]] = []
        self._fresh_audio: set[str] = set()   # audio this run may delete after the text is ready
        self._typed: set[str] = set()         # notes this run has sent to the focused app
        self._last_live: bool | None = None   # the screen border: black idle, red listening
        self.picked: str | None = None        # a note opened from the list (detail view)
        self.following = True   # the live note owns the selection until you browse

    # --- lifecycle ---------------------------------------------------------

    def compose(self) -> ComposeResult:
        yield Header(show_clock=True)
        with Horizontal(id="body"):
            with Vertical(id="sidebar"):
                yield Input(placeholder="Search notes…", id="search")
                yield NotesList(id="notes")
            with Vertical(id="main"):
                yield Static(id="status")
                with VerticalScroll(id="chat"):
                    yield Static(id="chat-body")
                with Vertical(id="detail"):
                    yield Static(id="title")
                    yield Static(id="note")
                    yield Static(id="preview")
        yield Static(id="log")
        yield Footer()

    def on_mount(self):
        self.store = NoteStore(base=self.data_root)
        self.settings = Settings(base=self.data_root)
        if self.data_root is not None:
            dictionary.use_base(self.data_root)
        self.session = Session(self.store, self.settings.engine, str(models.ensure_vad()),
                               self.listener, language=self.settings.language)
        self.session.auto_split = self.settings.auto_split
        if self.settings.separate_speakers:
            self.session.set_separate_speakers(True)
        for note_id in self.store.recover_after_restart():
            self.session.retranscribe(note_id)
        try:
            self.source = open_source(self._on_frames, self._on_mic_error,
                                      file=self.feed, realtime=self.realtime,
                                      on_done=self._on_feed_done)
        except RuntimeError as e:
            self.state.update(error=str(e))
        self.set_interval(0.05, self._tick)
        self.set_interval(PREVIEW_SECONDS, self._preview_tick)
        self.query_one("#notes", ListView).focus()  # not the hidden search box
        self._refresh_list()
        self._refresh_note()
        self._refresh_header()
        self._refresh_status()
        if self.record_on_mount and self.settings.record_on_open:
            self.call_after_refresh(self._start_recording)

    def on_unmount(self):
        if self.source is not None:
            self.source.stop()
        if self.session is not None:
            self.session.stop()
            self.session.wait_idle()  # last note's text is already queued; keep it

    # --- audio -------------------------------------------------------------

    def _on_frames(self, samples: np.ndarray):
        if self.session is not None:
            self.session.feed(samples)

    def _on_mic_error(self, message: str):
        self.state.update(error=message, engine_message=message)

    def _on_feed_done(self):
        # FileSource thread: hop to the UI thread to end the note cleanly.
        self.call_from_thread(self._stop_recording)

    def _start_recording(self):
        if self.session is None or self.session.recording or self.source is None:
            return
        self.following = True
        note_id = self.session.start()
        self._selected = note_id
        if note_id:
            self._fresh_audio.add(note_id)
        self.source.start()
        self._rec_started = time.monotonic()
        self.state.mark_dirty()

    def _stop_recording(self):
        if self.session is not None and self.session.recording:
            self.session.stop()
        if self.source is not None:
            self.source.stop()
        self._rec_started = None
        self.state.mark_dirty()

    def _preview_tick(self):
        if self.session is not None and self.session.recording:
            self.session.preview_tick()

    # --- the small status log ---------------------------------------------

    def say(self, message: str):
        """Stream a short line into the status strip — never a toast."""
        if self._log and self._log[-1][1] == message:
            self._log[-1] = (time.monotonic(), message)
            return
        self._log.append((time.monotonic(), message))
        del self._log[:-3]
        self._paint_log()

    def _paint_log(self):
        widget = self.query_one("#log", Static)
        if not self._log:
            widget.styles.display = "none"
            widget.update("")
            return
        widget.styles.display = "block"
        text = Text()
        for index, (_, message) in enumerate(self._log):
            if index:
                text.append("\n")
            newest = index == len(self._log) - 1
            text.append(("› " if newest else "· ") + message,
                        style="italic" if newest else "dim")
        widget.update(text)

    # --- tick --------------------------------------------------------------

    def _tick(self):
        current = self._current_id()
        if current and (self.following or current != self._last_note_id):
            self._selected = current  # the live note (or a new one) takes the selection
        self._last_note_id = current
        snapshot = self.state.snapshot()
        self._drain_finished()
        if snapshot or self._rec_started is not None:
            self._refresh_status(snapshot)
        if self.session is not None and self.session.recording and time.monotonic() - self._last_note_paint > 0.2:
            # The live preview changes without touching the notes file.
            self._last_note_paint = time.monotonic()
            self._refresh_note(snapshot)
        if time.monotonic() - self._last_list > 0.3 and self.state.take_dirty():
            self._last_list = time.monotonic()
            self._refresh_list()
            self._refresh_note(snapshot)
        if self._log and time.monotonic() - self._log[0][0] > 12:
            self._log = [entry for entry in self._log if time.monotonic() - entry[0] <= 12]
            self._paint_log()
        if self.session is not None and self.session.recording and current:
            self._fresh_audio.add(current)
        self._discard_audio()

    def _discard_audio(self):
        """The text is the note; the voice does not stay on disk."""
        if not self._fresh_audio or self.store is None:
            return
        for note_id in list(self._fresh_audio):
            note = self.store.get(note_id)
            if note is None:
                self._fresh_audio.discard(note_id)
            elif note.get("status") == DONE and note.get("audioFileName"):
                self.store.delete_audio(note_id)
                self._fresh_audio.discard(note_id)

    def _refresh_status(self, snapshot: dict | None = None):
        assert self.session is not None
        if snapshot is None:
            snapshot = self.state.snapshot()
        try:
            self._paint_status(snapshot)
        except NoMatches:
            pass  # the screen is going away; nothing left to paint

    def _paint_status(self, snapshot: dict):
        assert self.session is not None
        live = self.session.recording
        if live != self._last_live:
            self._last_live = live
            self.screen.styles.border = ("round", "red" if live else "black")
        if self.session.recording:
            seconds = int(time.monotonic() - self._rec_started) if self._rec_started else 0
            marker = "[bold]● Listening[/] %d:%02d" % (seconds // 60, seconds % 60)
            behind = self.session.behind_seconds()
            if behind:
                # A stalled model must not read as a quiet room.
                marker += f"  [yellow]{behind}s behind[/]"
        else:
            marker = "[dim]○ ready[/]"
        bar = ("[bold]" if snapshot["speaking"] else "[dim]") + braille_meter(snapshot["level"]) + "[/]"
        model = self.session.choice.short_name
        extra = snapshot["engine_message"] or snapshot["error"]
        text = f"{marker}  {bar}"
        if self.settings.copy_when_done:
            text += " [dim]⧉[/]"
        remaining = self.session.seconds_to_split()
        if remaining is not None:
            secs = max(0, int(remaining + 0.5))
            when = f"{secs // 60}:{secs % 60:02d}" if secs >= 60 else f"{secs}s"
            # The bar empties as the split approaches, and the last moments turn
            # red so the split is coming without anyone reading a number.
            total = self.session.split_total()
            colour = ("bold red" if remaining <= 1.0 else
                      "yellow" if total and remaining <= total * 0.34 else "dim")
            text += f"  [{colour}]{split_meter(remaining, total)} {when}[/]"
        text += f"  [dim]{escape(model)}[/]"
        if extra:
            text += f"  [yellow]{escape(extra)}[/]"
        if text != self._last_status:
            self._last_status = text
            self.query_one("#status", Static).update(text)

    def _notes_for_list(self) -> list[dict]:
        assert self.store is not None
        notes = [n for n in self.store.all() if n.get("status") != RECORDING or n["id"] == self._current_id()]
        if self._filter:
            notes = [n for n in notes if self._filter in current_text(n).lower()]
        pinned = sorted((n for n in notes if n.get("pinned")), key=lambda n: n.get("pinnedAt") or 0, reverse=True)
        rest = sorted((n for n in notes if not n.get("pinned")), key=lambda n: n["createdAt"], reverse=True)
        return pinned + rest

    def _refresh_list(self):
        assert self.store is not None
        try:
            self._fill_list()
        except NoMatches:
            pass  # the screen is going away; nothing left to list

    def _fill_list(self):
        notes = self._notes_for_list()
        ids = [n["id"] for n in notes]
        if self._selected not in ids:
            self._selected = ids[0] if ids else None
        view = self.query_one("#notes", ListView)
        view.clear()
        self._rows = []
        if not notes:
            item = ListItem(Label("[dim]No notes yet — press space to listen[/]", markup=True), disabled=True)
            view.append(item)
            self._rows.append(None)
            return
        pinned = [n for n in notes if n.get("pinned")]
        rest = [n for n in notes if not n.get("pinned")]
        wanted_index = 0
        for group, label in ((pinned, "Pinned"), (rest, None)):
            last_day = None
            for note in group:
                if label == "Pinned" and note is group[0]:
                    view.append(ListItem(Label("[b]Pinned[/]", markup=True), disabled=True))
                    self._rows.append(None)
                if label is None:
                    day = dates.day_label(note["createdAt"])
                    if day != last_day:
                        last_day = day
                        view.append(ListItem(Label(f"[b]{escape(day)}[/]", markup=True), disabled=True))
                        self._rows.append(None)
                row = self._note_row(note)
                if note["id"] == self._selected or (self._selected is None and note["id"] == self._current_id()):
                    wanted_index = len(self._rows)
                view.append(ListItem(Label(row, markup=True)))
                self._rows.append(note["id"])
        if not any(self._rows):
            return
        try:
            view.index = wanted_index
        except Exception:  # noqa: BLE001 — an empty view has no index to set
            pass

    def _note_row(self, note: dict) -> str:
        status = note.get("status")
        if status == RECORDING:
            icon = "[red]●[/] "
        elif status in (PENDING, IN_PROGRESS):
            icon = "[yellow]…[/] "
        elif status == FAILED:
            icon = "[red]![/] "
        else:
            icon = ""
        star = "★ " if note.get("pinned") else ""
        text = (current_text(note) or note.get("partialText") or "").replace("\n", " ")
        if not text:
            text = "(listening…)" if status == RECORDING else "(no speech)"
        text = text if len(text) <= 64 else text[:63] + "…"
        when = dates.relative(note["createdAt"])
        return f"{icon}[dim]{when:>10}[/]  {star}{escape(text)}"

    def _current_id(self) -> str | None:
        return self.session.current_note if self.session is not None else None

    def _refresh_note(self, snapshot: dict | None = None):
        assert self.store is not None
        if snapshot is None:
            snapshot = self.state.snapshot()
        try:
            if self.picked:
                self._refresh_detail(snapshot)
            else:
                self._refresh_chat(snapshot)
        except NoMatches:
            # A message that arrived while the screen was going away: the note
            # list can highlight a row during teardown, and querying a widget
            # that is no longer composed must not take the app down.
            return

    def _refresh_detail(self, snapshot: dict | None = None):
        assert self.store is not None
        if snapshot is None:
            snapshot = self.state.snapshot()
        note_id = self.picked
        title = self.query_one("#title", Static)
        body = self.query_one("#note", Static)
        preview = self.query_one("#preview", Static)
        note = self.store.get(note_id) if note_id else None
        if note is None:
            title.update("[b]No note selected[/]")
            body.update("[dim]Press space to listen; notes appear on the left.[/]")
            preview.update("")
            return
        when = dates.absolute(note["createdAt"])
        duration = note.get("durationSeconds") or 0
        status = note.get("status") or ""
        state = {"RECORDING": "listening", "PENDING": "waiting for the model",
                 "IN_PROGRESS": "transcribing again", "DONE": "done", "FAILED": "failed"}.get(status, status)
        revision = (note.get("revisions") or [{}])[-1]
        engine = revision.get("engine")
        meta = f"{when} · {int(duration // 60)}:{int(duration % 60):02d} · {state}"
        if engine:
            meta += f" · {engine}"
        if note.get("pinned"):
            meta += " · pinned"
        title.update(f"[b]{escape(meta)}[/]")
        text = current_text(note) or note.get("partialText") or ""
        if note.get("lastError"):
            text += f"\n\n[red]{escape(str(note['lastError']))}[/]"
        body.update(escape(text) if text else "[dim](nothing said yet)[/]")
        if snapshot["preview"] and snapshot["preview_note"] in (note_id, self._current_id()):
            preview.update(f"[i]{escape(snapshot['preview'])}[/]")
        else:
            preview.update("")

    @staticmethod
    def _clock(ms: int) -> str:
        return time.strftime("%H:%M", time.localtime(ms / 1000))

    def _refresh_chat(self, snapshot: dict | None = None):
        """The same feed as the GNOME window: notes in one column, oldest first,
        the live one streaming in place at the bottom."""
        assert self.store is not None
        if snapshot is None:
            snapshot = self.state.snapshot()
        notes = self._notes_for_list()
        pinned = [n for n in notes if n.get("pinned")]
        rest = [n for n in notes if not n.get("pinned")]
        rest.reverse()  # oldest first: a conversation reads downwards
        ordered = (pinned + rest)[-40:]
        text = Text()
        group = None
        viewport = self.query_one("#chat").size.width
        if viewport <= 4:
            return  # not laid out yet; the next tick will paint it
        width = viewport - 2
        for note in ordered:
            label = "Pinned" if note.get("pinned") else dates.day_label(note["createdAt"])
            if label != group:
                if text.plain:
                    text.append("\n")
                text.append(f"── {label} ", style="dim")
                text.append("─" * 12, style="dim")
                text.append("\n")
                group = label
            live = note["id"] == self._current_id() and self.session is not None and self.session.recording
            said = (current_text(note) or note.get("partialText") or "").replace("\n", " ")
            pad = 11 if note.get("pinned") else 9
            text.append("▸ " if note["id"] == self._selected else "  ", style="dim")
            text.append(self._clock(note["createdAt"]), style="dim")
            text.append("  ")
            if note.get("pinned"):
                text.append("★ ", style="yellow")
            lines = textwrap.wrap(said, max(20, width - pad)) if said else []
            if lines:
                text.append(lines[0])
                for line in lines[1:]:
                    text.append("\n" + " " * pad + line)
            elif live:
                text.append("Listening…", style="italic")
            else:
                text.append("(no speech)", style="dim")
            preview = snapshot["preview"] if live and snapshot["preview_note"] in (note["id"], self._current_id()) else ""
            if preview:
                for line in textwrap.wrap(preview, max(20, width - 9)):
                    text.append("\n" + " " * 9 + line, style="italic dim")
            text.append("\n\n")
        if not ordered:
            text.append("No notes yet — press space to listen.", style="dim")
        scroller = self.query_one("#chat", VerticalScroll)
        at_bottom = scroller.scroll_offset.y >= scroller.max_scroll_y - 2
        self.query_one("#chat-body", Static).update(text)
        if at_bottom or self.following:
            scroller.scroll_end(animate=False)
            self.call_after_refresh(scroller.scroll_end, animate=False)

    # --- keys --------------------------------------------------------------

    def action_toggle_record(self):
        if self.session is not None and self.session.recording:
            self._stop_recording()
        else:
            self._start_recording()

    def action_split(self):
        if self.session is None or not self.session.recording:
            self.say("Not listening")
            return
        new_id = self.session.split()
        if new_id:
            self._selected = new_id
            self._fresh_audio.add(new_id)
            self.say("Split · new note")
        self.state.mark_dirty()

    def _shown_note(self) -> dict | None:
        note_id = self.picked or self._selected
        if note_id is None and self.query_one("#notes", ListView).index is not None:
            index = self.query_one("#notes", ListView).index or 0
            if 0 <= index < len(self._rows):
                note_id = self._rows[index]
        if note_id is None:
            note_id = self._current_id()
        return self.store.get(note_id) if note_id and self.store else None

    def _drain_finished(self):
        """Notes that just got their text: copy them when auto-copy is on, type
        them into the focused app when that is on."""
        while True:
            item = self.state.take_finished()
            if item is None:
                return
            note_id, text = item
            if not text:
                continue
            if self.settings.copy_when_done:
                self._copy_text(text)
            # Only what this run recorded, and only once: a note transcribed
            # again, or recovered at startup, is not dictation into another app.
            if (self.settings.paste_when_done and note_id in self._fresh_audio
                    and note_id not in self._typed):
                self._typed.add(note_id)  # marked before the worker: never twice
                self.run_worker(lambda text=text: self._type_note(text),
                                thread=True, exit_on_error=False)

    def _type_note(self, text: str):
        """Runs on a worker thread: sending keys must not stop the UI or the mic."""
        ok, how = typing_text.type_text(text)
        message = f"Typed into the app · {how}" if ok else f"Couldn't type: {how}"
        try:
            self.call_from_thread(self.say, message)
        except RuntimeError:
            pass  # the app was closed while the keys were going out

    def _copy_text(self, text: str):
        ok, how = clipboard.copy(text)
        if ok:
            self.say(f"Copied · {how}" if how != "osc52" else "Sent to the terminal · OSC 52")
            # A copy the user did not ask for still gets the toast: a note that
            # landed in the clipboard with no sign of it looks like nothing happened.
            self.notify(copy_preview(text), title=f"Copied · {how}", timeout=3)
        else:
            # A missing clipboard tool must never take the app down.
            self.say(f"Couldn't copy: {how}")

    def action_toggle_autocopy(self):
        self.settings.copy_when_done = not self.settings.copy_when_done
        if self.settings.copy_when_done:
            self.say("Auto-copy on · every finished note goes to the clipboard")
        else:
            self.say("Auto-copy off · press c to copy one")
        self._refresh_header()
        self._refresh_status()

    def action_toggle_type(self):
        """The same setting the desktop window's paste toggle uses."""
        on = not self.settings.paste_when_done
        self.settings.paste_when_done = on
        if on:
            # Turning it on must not dump a note that already finished into another app.
            self._typed.update(self._fresh_audio)
            self.say("Paste into app: on · click into the app you're dictating into; "
                     "the mic keeps recording and the finished note is typed there")
        else:
            self.say("Paste into app: off")
        self._refresh_header()
        self._refresh_status()

    def action_edit_note(self):
        """Edits the shown note in $EDITOR, then offers the new words for the dictionary."""
        note = self._shown_note()
        if note is None or self.store is None:
            self.say("Nothing to edit")
            return
        before = current_text(note) or note.get("partialText") or ""
        live = self.session.current_note if self.session is not None else None
        if live and note["id"] == live and before and self.session is not None:
            # The words are still arriving: end the note first, as `n` does, so
            # the edit lands on finished text and the dictation carries on into
            # the next note.
            self.session.split()
            note = self.store.get(note["id"]) or note
            before = current_text(note) or note.get("partialText") or before
        # Hand the terminal to the editor when it can be handed over; a driver
        # that cannot suspend (the headless tests) runs the editor inline.
        driver = getattr(self, "_driver", None)
        if driver is not None and getattr(driver, "can_suspend", False):
            with self.suspend():
                after = editor.run(before)
        else:
            after = editor.run(before)
        if after is None:
            self.say("Edit cancelled")
            return
        if after == before:
            self.say("No changes")
            return
        self.store.add_revision(note["id"], after, "EDIT")
        # Marks the note as corrected, so the transcript that was still on its
        # way does not land on top of the user's words.
        self.store.update(note["id"], editedAt=now_ms())
        self._refresh_list()
        self._refresh_note()
        self.say("Edited")
        if self.settings.copy_when_done:
            self._copy_text(after)
        words = dictionary.new_words(before, after, known=dictionary.known())
        if words:
            self.push_screen(_SaveWordsScreen(words), self._add_words)

    def _add_words(self, words: list[str] | None):
        if not words:
            return
        added = dictionary.add(words)
        self.say(f"Added {len(added)} word{'s' if len(added) != 1 else ''} to dictionary.txt"
                 if added else "Nothing new to add")

    def action_split_timing(self):
        """Asks for the pause that starts a new note, any number of seconds."""
        if self.session is None:
            return
        self.push_screen(_SplitScreen(), self._set_split_seconds)

    def _set_split_seconds(self, value: str | None):
        if value is None:
            return
        try:
            seconds = autosplit.clamp_seconds(int(str(value).strip()))
        except ValueError:
            self.say("Split timing needs a whole number of seconds, 1–3600")
            return
        rule = autosplit.custom(seconds)
        self.session.auto_split = rule
        self.settings.auto_split = rule
        self.say(f"Split after {rule.silence_seconds} s of silence")
        self._refresh_status()

    def _refresh_header(self):
        """The top bar always shows both delivery settings, so neither auto-copy
        nor paste-into-app is a state you have to remember to check."""
        copy = "auto-copy on" if self.settings.copy_when_done else "auto-copy off"
        paste = "paste into app on" if self.settings.paste_when_done else "paste into app off"
        self.sub_title = f"{copy} · {paste}"

    def _last_finished(self) -> dict | None:
        """The most recent note that finished transcribing, before the live one."""
        if self.store is None:
            return None
        live = self.session.current_note if self.session is not None else None
        best: dict | None = None
        for note in self.store.all():
            if note["id"] == live or note.get("status") != DONE or not current_text(note):
                continue
            if best is None or note["createdAt"] >= best["createdAt"]:
                best = note
        return best

    def action_copy_note(self):
        note = self._shown_note()
        text = ""
        if note:
            # A note still recording has no revision yet; its words are partial.
            text = current_text(note) or note.get("partialText") or ""
        live = self.session.current_note if self.session is not None else None
        if live and not self.picked and (note is None or note["id"] == live):
            # In the conversation view while listening, the live note is half
            # written: copy the note that did finish, which is the text worth
            # pasting anywhere.
            previous = self._last_finished()
            if previous is not None:
                text = current_text(previous)
        if not text:
            self.say("That note has no text yet")
            return
        self._copy_text(text)

    def action_pin_note(self):
        note = self._shown_note()
        if not note or self.store is None:
            return
        pinned = not note.get("pinned")
        self.store.update(note["id"], pinned=pinned, pinnedAt=now_ms() if pinned else None)
        self.state.mark_dirty()
        self.say("Pinned" if pinned else "Unpinned")

    def action_toggle_speakers(self):
        if self.session is None:
            return
        on = not self.session.separate_speakers
        self.settings.separate_speakers = on
        self.session.set_separate_speakers(on)
        self.say("Speakers: on for the next note" if on else "Speakers: off")

    def action_retranscribe(self):
        note = self._shown_note()
        if not note or self.session is None:
            return
        path = self.store.audio_path(note) if self.store else None
        if path is None or not path.exists():
            self.say("No audio kept · text only")
            return
        self.session.retranscribe(note["id"])
        self.say(f"Again · {self.session.choice.short_name}")
        self.state.mark_dirty()

    def action_search(self):
        search = self.query_one("#search", Input)
        search.styles.display = "block"
        search.focus()

    def action_close_search(self):
        search = self.query_one("#search", Input)
        if search.styles.display != "none":
            search.value = ""
            self._filter = ""
            search.styles.display = "none"
            self.query_one("#notes", ListView).focus()
            self.state.mark_dirty()
        elif self._close_detail():
            self.query_one("#notes", ListView).focus()
        else:
            self.query_one("#notes", ListView).focus()

    def _open_note(self, note_id: str | None):
        """Show one note instead of the feed, until escape."""
        if not note_id:
            return
        self.picked = note_id
        self._selected = note_id
        self.following = False
        self.query_one("#chat").styles.display = "none"
        self.query_one("#detail").styles.display = "block"
        self._refresh_note()

    def _close_detail(self) -> bool:
        if self.picked is None:
            return False
        self.picked = None
        self.following = True
        self.query_one("#detail").styles.display = "none"
        self.query_one("#chat").styles.display = "block"
        self._refresh_chat()
        return True

    # --- list events -------------------------------------------------------

    def on_input_changed(self, event: Input.Changed):
        self._filter = event.value.strip().lower()
        if self._filter and not self._notes_for_list():
            self.say(f"No notes match “{event.value.strip()}”")
        self.state.mark_dirty()

    def on_list_view_highlighted(self, event: ListView.Highlighted):
        if self.following and self.session is not None and self.session.recording:
            return  # a rebuilt list must not drag the pane off the live note
        index = event.list_view.index
        if index is not None and 0 <= index < len(self._rows) and self._rows[index]:
            self._selected = self._rows[index]
            self._refresh_note()

    def on_list_view_selected(self, event: ListView.Selected):
        index = event.list_view.index
        if index is not None and 0 <= index < len(self._rows):
            self._open_note(self._rows[index])


def run_tui(feed: str | None = None, realtime: bool = True) -> int:
    VoicepadApp(feed=feed, realtime=realtime).run()
    return 0
