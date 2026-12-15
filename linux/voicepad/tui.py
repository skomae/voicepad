"""The terminal app (Textual): the GTK window's flow, in a TTY.

It is a view over the same `session.Session` the desktop app uses — same VAD,
same auto-split rules, same live preview, same notes file — so a fix in the
pipeline lands here too. Only the UI and the microphone source are different:

    voicepad --tui                 # listen from the microphone
    voicepad --tui --feed memo.wav # play a WAV into the app, no microphone

Keys: space listen/stop, n split, c copy, A auto-copy, V paste into app, T
split after…, E edit, p pin, s speakers, S settings,
/ search, q quit. The four keys with unintended consequences are capitals, so
a stray lowercase press cannot fire them. Callbacks arrive on the ASR,
microphone and final-pass threads, so they only write to `_State`; a timer
paints it on the UI thread.

The note's audio is never written to disk: it is held in memory while the note
is recorded and dropped when it finishes. A crash therefore loses the current
recording, and a note cannot be transcribed again from a file afterwards.
"""

import os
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
from textual.command import DiscoveryHit, Hit, Hits, Provider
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

#: The final pass's status line, which the tick clears after a few seconds.
POLISHING, POLISHED = "Polishing…", "Polished"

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


def note_placeholder(status: str | None) -> str:
    """What an empty note reads as.

    Only a terminal note has heard "no speech": a note still queued for
    transcription is not transcribed yet, and calling it silent made a busy
    machine look like it lost the dictation.
    """
    if status == RECORDING:
        return "(listening…)"
    if status in (PENDING, IN_PROGRESS):
        return "(transcribing…)"
    return "(no speech)"


#: Seconds quit waits for the last transcription: enough for a normal finish,
#: bounded so a wedged worker cannot hang the exit.
WAIT_IDLE_SECONDS = 2.0


def _wait_idle(session, timeout: float = WAIT_IDLE_SECONDS):
    """Let the queued text land, but never let quit hang on it.

    Returns True when the queue drained, False on timeout (or when the session
    predates the timed wait); anything unfinished is recovered at next launch.
    """
    try:
        return session.wait_idle(timeout=timeout)
    except TypeError:  # a session without the timed wait: the old blocking call
        session.wait_idle()
        return True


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


class _SettingsScreen(ModalScreen[str | None]):
    """The terminal app's settings: what it keeps, and the model options.

    The rows are selectable (enter or a click) and `f` / `r` / `d` are shortcuts;
    `d` — the download row — is the only place that download ever starts.
    (`p` is pin in the main view, so the prefilter shortcut is `r`.)
    """

    BINDINGS = [
        Binding("f", "final_pass", "Final pass", show=True),
        Binding("r", "prefilter", "Prefilter", show=True),
        Binding("d", "download", "Download model", show=True),
        Binding("escape", "close", "Close", show=False),
    ]

    def __init__(self, final_pass: bool, installed: bool, prefilter: bool = True):
        super().__init__()
        self.final_pass = final_pass
        self.installed = installed
        self.prefilter = prefilter

    def compose(self) -> ComposeResult:
        yield Vertical(
            Static("[b]Settings[/b]"),
            Static("Audio never reaches the disk: it is held in memory for the life\n"
                   "of the note, so a crash loses the current recording, and a note\n"
                   "cannot be transcribed again from a file afterwards.\n"
                   "[dim]Automatic clean-up only applies to notes that still have a\n"
                   "recording on disk (legacy notes and imports).[/dim]", id="memory-note"),
            ListView(
                ListItem(Label(self._final_row(), markup=True), id="final-pass"),
                ListItem(Label(self._prefilter_row(), markup=True), id="prefilter"),
                ListItem(Label(self._download_row(), markup=True), id="download"),
                ListItem(Label("[b]Close[/b]"), id="close"),
                id="settings-rows",
            ),
            Static("[b]f[/b] final pass · [b]r[/b] prefilter · [b]d[/b] download · [b]escape[/b] closes"),
            id="settings",
        )

    def _final_row(self) -> str:
        state = "[green]on[/] · each finished note is transcribed again" if self.final_pass \
            else "[dim]off[/]"
        return f"[b]Final pass[/] (Qwen3-ASR 0.6B): {state}"

    def _prefilter_row(self) -> str:
        state = "[green]on[/] · quiet input is boosted before the VAD and the model" if self.prefilter \
            else "[dim]off[/] · raw audio goes straight to the VAD and the model"
        return f"[b]Prefilter (normalize quiet input)[/]: {state}"

    def _download_row(self) -> str:
        if self.installed:
            return "[b]Final pass model[/]: downloaded"
        return f"[b]Download the final pass model (~{models.FINAL_PASS.size_mb} MB)[/]"

    def on_list_view_selected(self, event: ListView.Selected) -> None:
        row = event.item.id
        if row == "final-pass":
            self.action_final_pass()
        elif row == "prefilter":
            self.action_prefilter()
        elif row == "download":
            self.action_download()
        else:
            self.action_close()

    def action_final_pass(self) -> None:
        self.dismiss("final_pass")

    def action_prefilter(self) -> None:
        self.dismiss("prefilter")

    def action_download(self) -> None:
        self.dismiss("download")

    def action_close(self) -> None:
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
        self.polish = ""            # "Polishing…" or "Polished", cleared by the tick
        self.polish_note: str | None = None
        self.polish_at = 0.0        # time.monotonic() of the last change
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
                     "engine_ready", "error", "polish", "polish_note", "polish_at")}
            self.changed = False
            return data

    def take_polish(self, max_age: float = 4.0) -> str:
        """The final-pass line to show now, and forget it once it has been up
        long enough that it would only be noise."""
        with self._lock:
            if not self.polish:
                return ""
            text = self.polish
            if self.polish != POLISHING and time.monotonic() - self.polish_at > max_age:
                self.polish, self.polish_note = "", None
                self.changed = True
                return ""
            return text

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

    def on_polish_state(self, note_id, state):
        if state in ("polishing", "polished"):
            self.state.update(polish=POLISHING if state == "polishing" else POLISHED,
                              polish_note=note_id, polish_at=time.monotonic())
            self.state.mark_dirty()
        else:
            self.state.update(polish="", polish_note=None)


class DictionaryProvider(Provider):
    """Offers dictionary.txt editing in the command palette (Ctrl+P)."""

    async def search(self, query: str) -> Hits:
        if not dictionary.enabled():
            return
        matcher = self.matcher(query)
        if (match := matcher.match("edit dictionary")) > 0:
            yield Hit(match, matcher.highlight("Edit dictionary"),
                      self.edit_dictionary, help="Open dictionary.txt in $EDITOR")

    async def discover(self) -> Hits:
        if not dictionary.enabled():
            return
        yield DiscoveryHit("Edit dictionary", self.edit_dictionary,
                          help="Open dictionary.txt in $EDITOR")

    def edit_dictionary(self) -> None:
        self.app.action_edit_dictionary()


class VoicepadApp(App):
    TITLE = "VoicePad"
    SUB_TITLE = "on-device voice notes"
    COMMANDS = {DictionaryProvider}
    CSS = """
    Screen { background: $surface; border: round black; }
    #body { height: 1fr; }
    #sidebar { width: 42%; border-right: solid $primary-darken-2; }
    #search { display: none; margin: 0; }
    #notes { height: 1fr; background: $surface; }
    #notes ListItem Label { width: 1fr; text-wrap: nowrap; text-overflow: ellipsis; }
    #main { width: 1fr; padding: 1 2; }
    #selected-note { height: 1fr; border-bottom: solid $primary-darken-2; overflow-y: auto; }
    #live-note { height: 1fr; overflow-y: auto; }
    #status { height: 1; color: $text-muted; }
    #log { height: auto; max-height: 3; padding: 0 2; display: none; color: $text-muted; }
    #selected-text { padding: 0 0 1 0; }
    #live-text { padding: 0 0 1 0; }
    .preview { text-style: italic; color: $text-muted; }
    .divider { color: $text-muted; text-style: bold; background: $surface; }
    .empty { color: $text-muted; }
    #selected-note:focus-within { border: none; }
    #live-note:focus-within { border: none; }
    #settings { width: 72; height: auto; padding: 1 2; border: round $primary; background: $surface; }
    #settings-rows { height: auto; max-height: 8; }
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
        Binding("S", "settings", "Settings"),
        Binding("slash", "search", "Search"),
        Binding("escape", "close_search", show=False),
        Binding("q", "quit", "Quit"),
    ]

    def __init__(self, feed: str | None = None, realtime: bool = True,
                 record: bool = True, data_dir: Path | None = None):
        super().__init__()
        # A WAV standing in for the microphone (tests, a demo without a mic).
        stand_in = os.environ.get("VOICEPAD_MIC_FILE") or None
        self.feed = feed or stand_in
        # A stand-in file is fed as fast as the pipeline takes it; the real
        # microphone always runs in real time.
        self.realtime = realtime if (feed or not stand_in) else False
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
        self._recorded_here: set[str] = set()  # notes this run recorded (paste once)
        self._typed: set[str] = set()         # notes this run has sent to the focused app
        self._last_live: bool | None = None   # the screen border: black idle, red listening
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
                with VerticalScroll(id="selected-note"):
                    yield Static(id="selected-text")
                with Vertical(id="live-note"):
                    yield Static(id="live-text")
                    yield Static(id="live-preview", classes="preview")
        yield Static(id="log")
        yield Footer()

    def on_mount(self):
        self.store = NoteStore(base=self.data_root)
        self.settings = Settings(base=self.data_root)
        if self.data_root is not None:
            dictionary.use_base(self.data_root)
        self.session = Session(self.store, self.settings.engine, str(models.ensure_vad()),
                               self.listener, language=self.settings.language,
                               final_pass=self.settings.final_pass,
                               dictionary_enabled=self.settings.dictionary_enabled,
                               audio_prefilter=self.settings.audio_prefilter)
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
            # last note's text is already queued; wait for it, but not forever
            _wait_idle(self.session)
        if self.store is not None:
            self.store.close()  # a note finished within the debounce window must not die with the app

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
            self._recorded_here.add(note_id)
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
        if self.store is not None:
            self.store.flush_if_due()  # the debounce may delay a write, never swallow one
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
            self._recorded_here.add(current)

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
            if getattr(self.session, "low_input", False):
                # A warning only: a quiet input never changes the state — the
                # recording carries on, and the other app holding the mic is
                # usually the thing to fix.
                marker += "  [yellow]input very quiet — check input device / other apps using the mic[/]"
        else:
            marker = "[dim]○ ready[/]"
        bar = ("[bold]" if snapshot["speaking"] else "[dim]") + braille_meter(snapshot["level"]) + "[/]"
        model = self.session.choice.short_name
        extra = snapshot["engine_message"] or snapshot["error"]
        text = f"{marker}  {bar}"
        if self.settings.copy_when_done:
            text += " [dim]⧉[/]"
        dropped = getattr(self.session, "dropped_utterances", 0) or 0
        if dropped > 0:
            # Whole utterances the model fell behind on: the words are gone,
            # so the count must be visible rather than only the delay.
            text += (f"  [yellow]dropped {dropped} "
                     f"utterance{'s' if dropped != 1 else ''} (model behind)[/]")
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
        polish = self.state.take_polish()
        if polish:
            style = "yellow" if polish == POLISHING else "green"
            text += f"  [{style}]{escape(polish)}[/]"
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
        return sorted(notes, key=lambda n: n["createdAt"], reverse=True)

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
            text = note_placeholder(status)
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
            self._refresh_panes(snapshot)
        except NoMatches:
            # A message that arrived while the screen was going away: the note
            # list can highlight a row during teardown, and querying a widget
            # that is no longer composed must not take the app down.
            return

    @staticmethod
    def _clock(ms: int) -> str:
        return time.strftime("%H:%M", time.localtime(ms / 1000))

    def _refresh_panes(self, snapshot: dict | None = None):
        """The right pane: all finished notes (transcript) above, live note below."""
        assert self.store is not None
        if snapshot is None:
            snapshot = self.state.snapshot()
        viewport = self.query_one("#selected-note").size.width
        width = max(20, viewport - 4) if viewport > 4 else 60

        # --- top pane: transcript of all finished notes -----------------------
        notes = self._notes_for_list()
        recording = self._current_id()

        top = Text()
        group = None
        for i, n in enumerate(notes):
            if n["id"] == recording:
                continue  # live note goes in the bottom pane
            label = dates.day_label(n["createdAt"])
            if label != group:
                if top.plain:
                    top.append("\n")
                top.append(f"── {label} ", style="dim")
                top.append("─" * 12, style="dim")
                top.append("\n")
                group = label
            said = (current_text(n) or n.get("partialText") or "").replace("\n", " ")
            top.append(self._clock(n["createdAt"]), style="dim")
            top.append("  ")
            if n.get("pinned"):
                top.append("★ ", style="yellow")
            if said:
                wrapped = textwrap.wrap(said, width=width - 10) if len(said) > width - 10 else [said]
                top.append(wrapped[0])
                for line in wrapped[1:]:
                    top.append("\n" + " " * 10 + line)
            else:
                top.append(note_placeholder(n.get("status")), style="dim")
            top.append("\n\n")

        if not top.plain:
            top.append("No notes yet — press space to listen.", style="dim")

        scroller = self.query_one("#selected-note", VerticalScroll)
        self.query_one("#selected-text", Static).update(top)
        # Scroll to the last finished note (or the top if none exist)
        scroller.scroll_end(animate=False)
        self.call_after_refresh(scroller.scroll_end, animate=False)

        # --- bottom pane: live note --------------------------------------------
        live_id = self._current_id()
        live_w = self.query_one("#live-text", Static)
        preview_w = self.query_one("#live-preview", Static)
        if live_id and self.session is not None and self.session.recording:
            live_note = self.store.get(live_id)
            text = (current_text(live_note) or (live_note or {}).get("partialText") or "") if live_note else ""
            live_w.update(escape(text) if text else "[italic]Listening…[/]")
            preview = snapshot["preview"] if snapshot.get("preview_note") == live_id else ""
            preview_w.update(f"[i]{escape(preview)}[/]" if preview else "")
        else:
            live_w.update("")
            preview_w.update("")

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
            self._recorded_here.add(new_id)
            self.say("Split · new note")
        self.state.mark_dirty()

    def _shown_note(self) -> dict | None:
        note_id = self._selected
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
            # Only what this run recorded, and only once: a note recovered at
            # startup is not dictation into another app.
            if (self.settings.paste_when_done and note_id in self._recorded_here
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
            self._typed.update(self._recorded_here)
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
        self.store.flush_now()  # a user's words beat the debounce
        self._refresh_list()
        self._refresh_note()
        self.say("Edited")
        if self.settings.copy_when_done:
            self._copy_text(after)
        if dictionary.enabled():
            words = dictionary.new_words(before, after, known=dictionary.known())
            if words:
                self.push_screen(_SaveWordsScreen(words), self._add_words)

    def _add_words(self, words: list[str] | None):
        if not words or not dictionary.enabled():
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
        text = (current_text(note) or note.get("partialText") or "") if note else ""
        live = self.session.current_note if self.session is not None else None
        if live and (note is None or note["id"] == live):
            # While listening, the live note is half written: copy the note that
            # did finish — that is the text worth pasting anywhere.
            previous = self._last_finished()
            if previous is not None:
                text = current_text(previous)
        if not text:
            self.say("Nothing to copy" if note is None else "That note has no text yet")
            return
        self._copy_text(text)

    def action_edit_dictionary(self):
        """Opens dictionary.txt in $EDITOR."""
        if not dictionary.enabled():
            self.say("Dictionary is off — set dictionaryEnabled in settings.json to use it")
            return
        dp = dictionary.path()
        before = dp.read_text(encoding="utf-8") if dp.exists() else ""
        driver = getattr(self, "_driver", None)
        if driver is not None and getattr(driver, "can_suspend", False):
            with self.suspend():
                after = editor.run(before)
        else:
            after = editor.run(before)
        if after is None:
            self.say("Dictionary edit cancelled")
            return
        if after == before:
            self.say("No changes")
            return
        dp.write_text(after)
        dictionary._cache = None
        self.say("Dictionary saved")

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

    def action_settings(self):
        """`S`: what is kept, the final pass, the prefilter, and the final
        pass's model download."""
        self.push_screen(
            _SettingsScreen(self.settings.final_pass, models.final_pass_installed(),
                            self.settings.audio_prefilter),
            self._settings_chosen)

    def _settings_chosen(self, choice: str | None):
        if choice == "final_pass":
            on = not self.settings.final_pass
            self.settings.final_pass = on
            if self.session is not None:
                self.session.final_pass = on
            if on and not models.final_pass_installed():
                self.say("Final pass on · download its model first (S, then d)")
            else:
                self.say("Final pass: on for the next note" if on else "Final pass: off")
        elif choice == "prefilter":
            on = not self.settings.audio_prefilter
            self.settings.audio_prefilter = on
            if self.session is not None:
                self.session.audio_prefilter = on
            self.say("Prefilter: on for the next note" if on
                     else "Prefilter: off · raw audio to the model")
        elif choice == "download":
            self.say("Downloading the final pass model…")
            self.run_worker(self._download_final_pass, thread=True, exit_on_error=False)

    def _download_final_pass(self):
        """Worker thread: the one place the 937 MB model is ever fetched."""
        say = self.listener.on_engine_state
        try:
            if models.final_pass_installed():
                self.call_from_thread(self.say, "Final pass model already downloaded")
            else:
                say("downloading", 0.0,
                    f"Downloading the final pass model (~{models.FINAL_PASS.size_mb} MB)…")
                models.install_final_pass(
                    lambda p: say("downloading", p,
                                  f"Downloading the final pass model… {int(p * 100)}%"))
                say("ready", 1.0, "")
                self.call_from_thread(self.say, "Final pass model ready · turn it on in S")
        except Exception as e:  # noqa: BLE001 — a failed download must not take the app down
            say("error", 0.0, f"The final pass model isn't available: {e}")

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
        else:
            self.query_one("#notes", ListView).focus()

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
        """Double-click: follow to that note."""
        index = event.list_view.index
        if index is not None and 0 <= index < len(self._rows):
            self._selected = self._rows[index]
            self.following = False
            self._refresh_note()


def run_tui(feed: str | None = None, realtime: bool = True) -> int:
    VoicepadApp(feed=feed, realtime=realtime).run()
    return 0
