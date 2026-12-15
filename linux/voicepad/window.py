"""The VoicePad window (GTK 4 + libadwaita)."""

import os
import threading
import time

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gdk, Gio, GLib, GObject, Gtk, Pango  # noqa: E402

from . import (APP_ID, APP_NAME, VERSION, autosplit, cleanup, dates, finalpass_ui, models, paths,  # noqa: E402
               speakers)
from .audio import Microphone, Player  # noqa: E402
from .paste import Typist  # noqa: E402
from .notes import DONE, FAILED, IN_PROGRESS, PENDING, RECORDING, NoteStore, current_text  # noqa: E402
from .session import PREVIEW_SECONDS, Listener, Session  # noqa: E402
from .settings import Settings  # noqa: E402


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

SILENT_INPUT = 3 * 16000  # samples of exact zeros before warning

CSS = """
.recording-frame { box-shadow: inset 0 0 0 3px @destructive_bg_color; }
.note { padding: 12px 14px; }
.note.live { border: 2px solid alpha(@destructive_bg_color, 0.6); }
.note .text { font-size: 1.05em; }
.preview { opacity: 0.6; font-style: italic; }
.meta { font-size: 0.85em; opacity: 0.65; }
.record-button { min-width: 64px; min-height: 64px; border-radius: 9999px; }
.record-button image { -gtk-icon-size: 28px; }
.rec-dot { color: @destructive_bg_color; }
.bottom-bar { padding: 10px 16px 14px 16px; }
.toggle-on { background: @accent_bg_color; color: @accent_fg_color; }
.toggle-on:hover { background: mix(@accent_bg_color, @accent_fg_color, 0.1); }
.elapsed { font-variant-numeric: tabular-nums; font-weight: bold; }
.split-timer { font-variant-numeric: tabular-nums; font-size: 0.9em; opacity: 0.7; }
.day-divider { font-size: 0.85em; font-weight: bold; opacity: 0.75; }
"""


def _fmt_duration(seconds: float) -> str:
    s = int(round(seconds))
    return f"{s // 3600}:{s // 60 % 60:02d}:{s % 60:02d}" if s >= 3600 else f"{s // 60}:{s % 60:02d}"


class Waveform(Gtk.DrawingArea):
    """A visual voice level indicator. Two styles:
    - "spectrum": braille spectrum analyser with frequency bands (the old one)
    - "level": simple VU bar — height = current level, colour = green→yellow→red
    """

    STEP = 33          # ms between repaints, about 30 fps
    HOLD_FALL = 0.02   # how far the peak dots drop per repaint

    def __init__(self, style: str = "level"):
        super().__init__(content_height=60 if style == "spectrum" else 24, hexpand=True)
        self._style = style
        self._level = 0.0
        self._speech = False
        self._bands: list[float] = []
        self._hold: list[float] = []
        self.set_draw_func(self._draw)
        self._timer = None

    def set_style(self, style: str):
        """Switch between \"spectrum\" and \"level\" at runtime."""
        self._style = style
        self.set_content_height(60 if style == "spectrum" else 24)
        self.stop()
        self.start()

    def push(self, level: float, speech: bool):
        """Called from the session callback with the RMS level and whether speech."""
        self._level = level
        self._speech = speech

    def set_bands(self, bands):
        """Any thread: the latest spectrum, 0..1 per band (only used by \"spectrum\")."""
        self._bands = [float(v) for v in bands]

    def start(self):
        self._bands, self._hold = [], []
        if self._timer is None:
            self._timer = GLib.timeout_add(self.STEP, self._advance)
        self.queue_draw()

    def stop(self):
        if self._timer is not None:
            GLib.source_remove(self._timer)
            self._timer = None
        self._bands, self._hold = [], []
        self._level = 0.0
        self.queue_draw()

    def _advance(self):
        if self._style == "spectrum":
            if self._bands:
                if len(self._hold) != len(self._bands):
                    self._hold = list(self._bands)
                else:
                    self._hold = [max(v, h - self.HOLD_FALL) for v, h in zip(self._bands, self._hold)]
        self.queue_draw()
        return True

    # For spectrum style
    @staticmethod
    def _resample(values, count: int) -> list[float]:
        data = list(values)
        if not data:
            return [0.0] * count
        if len(data) == count:
            return data
        out = []
        for index in range(count):
            pos = index * (len(data) - 1) / max(1, count - 1)
            low = int(pos)
            high = min(len(data) - 1, low + 1)
            out.append(data[low] * (1 - (pos - low)) + data[high] * (pos - low))
        return out

    def _draw(self, _area, cr, width, height):
        if self._style == "spectrum":
            self._draw_spectrum(cr, width, height)
        else:
            self._draw_level(cr, width, height)

    def _draw_level(self, cr, width, height):
        """Simple VU-style bar: a single bar whose height = level, green→yellow→red."""
        if height < 1 or width < 1:
            return
        # Background: dark rounded plate
        r = height / 2
        cr.set_source_rgba(0.1, 0.1, 0.1, 0.6)
        cr.move_to(r, 0)
        cr.arc(width - r, 0, r, -1.5708, 0)
        cr.arc(width - r, height, r, 0, 1.5708)
        cr.arc(r, height, r, 1.5708, 3.14159)
        cr.arc(r, 0, r, 3.14159, 4.71239)
        cr.close_path()
        cr.fill()

        bar_h = max(2, int(height * self._level))
        if bar_h < 1:
            return
        # Colour gradient: green → yellow → red
        lvl = self._level
        if lvl < 0.4:
            r, g, b = lvl / 0.4 * 0.5, 0.7 + lvl / 0.4 * 0.3, 0.1
        elif lvl < 0.7:
            t = (lvl - 0.4) / 0.3
            r, g, b = 0.5 + t * 0.5, 1.0 - t * 0.3, 0.1
        else:
            t = (lvl - 0.7) / 0.3
            r, g, b = 1.0, 0.7 - t * 0.7, 0.1
        cr.set_source_rgba(r, g, b, 0.9)
        y = height - bar_h
        cr.move_to(r, y)
        cr.arc(width - r, y, r, -1.5708, 0)
        cr.line_to(width, height - r)
        cr.arc(width - r, height - bar_h, r, 0, 1.5708)
        cr.arc(r, height - bar_h, r, 1.5708, 3.14159)
        cr.close_path()
        cr.fill()

    def _draw_spectrum(self, cr, width, height):
        """The full braille spectrum analyser."""
        cr.set_source_rgba(0.04, 0.05, 0.045, 1.0)
        cr.rectangle(0, 0, width, height)
        cr.fill()
        if not self._bands:
            return
        rows = max(2, int(round(height / 14.0)))
        cell_h = height / rows
        dx = cell_h / 4
        cell_w = 2 * dx + dx * 0.5
        cells = max(1, int((width - dx * 0.5) // cell_w))
        values = self._resample(self._bands, cells)
        holds = self._resample(self._hold, cells) if self._hold else [0.0] * cells
        dots = rows * 4
        size = max(1.4, dx * 0.72)
        off, green, amber, red, peak = [], [], [], [], []
        for index, value in enumerate(values):
            x0 = index * cell_w + dx * 0.5
            lit = int(value * dots + 0.5)
            for step in range(dots):
                row_n = rows - 1 - step // 4
                y = row_n * cell_h + (3 - (step % 4) + 0.5) * dx
                if step < lit:
                    bucket = green if step < dots * 0.62 else amber if step < dots * 0.9 else red
                else:
                    bucket = off
                bucket.append((x0, y))
                bucket.append((x0 + dx, y))
            held = int(holds[index] * dots)
            if held:
                row_n = rows - 1 - min(dots - 1, held) // 4
                y = row_n * cell_h + (3 - (min(dots - 1, held) % 4) + 0.5) * dx
                peak.append((x0, y))
                peak.append((x0 + dx, y))
        for points, colour in ((off, (1.0, 1.0, 1.0, 0.07)),
                               (green, (0.28, 0.92, 0.38, 0.95)),
                               (amber, (0.97, 0.72, 0.16, 0.95)),
                               (red, (0.96, 0.25, 0.16, 0.95)),
                               (peak, (1.0, 1.0, 1.0, 0.85))):
            if not points:
                continue
            cr.set_source_rgba(*colour)
            for x, y in points:
                cr.rectangle(x - size / 2, y - size / 2, size, size)
            cr.fill()


class _UiListener(Listener):
    """Moves session callbacks onto the GTK main loop."""

    def __init__(self, win: "VoicePadWindow"):
        self.win = win

    def on_level(self, level, speech):
        self.win.waveform.push(level, speech)

    def on_spectrum(self, bands):
        self.win.waveform.set_bands(bands)

    def on_note_started(self, note_id):
        GLib.idle_add(self.win.on_note_started, note_id)

    def on_segment(self, note_id, text, full_text=None):
        GLib.idle_add(self.win.on_segment, note_id, full_text or text)

    def on_preview(self, note_id, text):
        GLib.idle_add(self.win.on_preview, note_id, text)

    def on_note_finished(self, note_id, text):
        GLib.idle_add(self.win.on_note_finished, note_id, text)

    def on_note_changed(self, note_id):
        GLib.idle_add(self.win.refresh)

    def on_engine_state(self, state, progress, message):
        GLib.idle_add(self.win.on_engine_state, state, progress, message)

    def on_polish_state(self, note_id, state):
        # Called from the polish thread: never touch a widget from here.
        GLib.idle_add(self.win.on_polish_state, note_id, state)


class VoicePadWindow(Adw.ApplicationWindow):
    def __init__(self, app: Adw.Application):
        super().__init__(application=app, title=APP_NAME, default_width=520, default_height=760)
        self.settings = Settings()
        self.store = NoteStore()
        self.store.recover_after_restart()
        self.live: dict[str, str] = {}
        self.preview: dict[str, str] = {}
        # The final pass: notes the polish thread is working on, the model
        # download in flight (progress, or None), and its last error.
        self.polishing: set[str] = set()
        self._polish_row = None
        self._polish_cancel: threading.Event | None = None
        self._polish_progress: float | None = None
        self._polish_error = ""
        self.started_at: float | None = None
        self.part = 0
        self.engine_state = ("loading", 0.0, "")
        self.query = ""
        self._pin_filter = False
        self.player = Player(lambda: GLib.idle_add(self.refresh))
        self.mic = Microphone(self._on_frames, lambda msg: GLib.idle_add(self._mic_failed, msg))
        self.typist = Typist(lambda: self.settings.paste_token,
                             lambda token: GLib.idle_add(setattr, self.settings, "paste_token", token))

        self._build()
        self.session = Session(self.store, self.settings.engine, str(models.ensure_vad()),
                               _UiListener(self), language=self.settings.language,
                               final_pass=self.settings.final_pass,
                               dictionary_enabled=self.settings.dictionary_enabled,
                               audio_prefilter=self.settings.audio_prefilter)
        self.session.auto_split = self.settings.auto_split
        if self.settings.separate_speakers:
            # Loads (and if needed downloads) the voice model straight away, so
            # the first note already separates.
            self.session.set_separate_speakers(True)
        self._update_auto_button()
        if self.settings.paste_when_done:
            self.typist.connect(self._paste_connected)
        self._cleaning = False
        GLib.idle_add(self.run_cleanup)
        GLib.timeout_add(cleanup.INTERVAL_MS, lambda: self.run_cleanup() or True)
        self.refresh()
        GLib.timeout_add(80, self._tick)
        GLib.timeout_add(int(PREVIEW_SECONDS * 1000), self._preview_tick)
        self.connect("close-request", self._on_close)
        # Spacebar toggles recording when no text entry is focused
        keys = Gtk.EventControllerKey()
        keys.connect("key-pressed", self._on_window_key)
        self.add_controller(keys)
        self.set_focus(self.record_button)
        if self.settings.record_on_open:
            self.start_recording()

    # --- layout -------------------------------------------------------------

    def _build(self):
        self.toasts = Adw.ToastOverlay()
        self.view = Adw.ToolbarView()
        self.toasts.set_child(self.view)
        self.set_content(self.toasts)

        header = Adw.HeaderBar()
        self.title = Adw.WindowTitle(title=APP_NAME, subtitle="Not recording")
        header.set_title_widget(self.title)

        self.model_button = Gtk.MenuButton(label=self.settings.engine.short_name,
                                           tooltip_text="Speech model")
        self.model_button.set_popover(self._model_popover())
        header.pack_start(self.model_button)

        menu = Gio.Menu()
        menu.append("Copy when done", "win.copy-when-done")
        menu.append("Separate speakers", "win.separate-speakers")
        menu.append("Record when opened", "win.record-on-open")
        section = Gio.Menu()
        section.append("Preferences", "win.preferences")
        section.append("Open notes folder", "win.open-folder")
        section.append("Keyboard shortcuts", "win.shortcuts")
        section.append("About VoicePad", "win.about")
        menu.append_section(None, section)
        header.pack_end(Gtk.MenuButton(icon_name="open-menu-symbolic", menu_model=menu, tooltip_text="Menu"))

        self.search_button = Gtk.ToggleButton(icon_name="system-search-symbolic", tooltip_text="Search notes")
        header.pack_end(self.search_button)

        # One click to copy each finished note to the clipboard automatically.
        self.copy_button = Gtk.ToggleButton(icon_name="edit-copy-symbolic",
                                            active=self.settings.copy_when_done,
                                            tooltip_text="Auto-copy: each finished note goes to the clipboard")
        self.copy_button.connect("toggled", lambda b: self._toggle_setting(
            self.lookup_action("copy-when-done"),
            GLib.Variant.new_boolean(b.get_active()), "copy_when_done"))
        self.copy_button.connect("notify::active", lambda *_: self._update_copy_button())
        self._update_copy_button()
        header.pack_end(self.copy_button)

        # One click to paste into the app you're using — visible from the
        # accent colour when it's on, so you know a note just spoken will
        # appear where you're typing. The first click explains the one-time
        # Remote Desktop permission; every toggle after that is instant.
        self.paste_button = Gtk.ToggleButton(icon_name="input-keyboard-symbolic", active=self.settings.paste_when_done,
                                             tooltip_text="Paste into app: type each finished note "
                                                          "into the window you're using")
        self.paste_button.connect("toggled", self._toggle_paste)
        self.paste_button.connect("notify::active", lambda *_: self._update_paste_button())
        self._update_paste_button()
        header.pack_end(self.paste_button)
        self.view.add_top_bar(header)

        self.search_bar = Gtk.SearchBar()
        entry = Gtk.SearchEntry(placeholder_text="Search notes", hexpand=True)
        entry.connect("search-changed", self._on_search)
        self.search_bar.set_child(Adw.Clamp(child=entry, maximum_size=640))
        self.search_bar.connect_entry(entry)
        self.search_button.bind_property("active", self.search_bar, "search-mode-enabled",
                                         GObject.BindingFlags.BIDIRECTIONAL)
        self.view.add_top_bar(self.search_bar)

        self.banner = Adw.Banner(revealed=False)
        self.banner.connect("button-clicked", lambda *_: self.session.set_engine(self.settings.engine))
        self.view.add_top_bar(self.banner)

        # Shown when the input delivers exact zeros: a sound card port with no
        # microphone behind it (common on mini PCs and desktops) looks like this.
        self.no_mic = Adw.Banner(revealed=False,
                                 title="No sound from the microphone. Is one connected? "
                                       "Pick the input in Settings → Sound.")
        self.view.add_top_bar(self.no_mic)
        self._zero_samples = 0

        # Progress for the one-off final pass model download. Its own banner: the
        # one above retries the live engine, and must not be clicked for this.
        self.polish_banner = Adw.Banner(revealed=False)
        self.view.add_top_bar(self.polish_banner)

        self.scroller = Gtk.ScrolledWindow(vexpand=True, hscrollbar_policy=Gtk.PolicyType.NEVER)
        self.list_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=10,
                                margin_top=12, margin_bottom=12, margin_start=12, margin_end=12)
        self.scroller.set_child(Adw.Clamp(child=self.list_box, maximum_size=760))
        self.empty = Adw.StatusPage(icon_name="audio-input-microphone-symbolic", title="Say something",
                                    description="Speech is transcribed on this computer as you talk. "
                                                "Pauses split it into sentences; nothing leaves the device.",
                                    vexpand=True)
        self.stack = Gtk.Stack()
        self.stack.add_named(self.scroller, "notes")
        self.stack.add_named(self.empty, "empty")
        self.view.set_content(self.stack)

        bottom = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8, css_classes=["bottom-bar"])
        row = Gtk.CenterBox()
        left_box = Gtk.Box(spacing=2)
        self.split_label = Gtk.Label(label="", css_classes=["split-timer"], xalign=0)
        left_box.append(self.split_label)
        self.pin_toggle = Gtk.ToggleButton(icon_name="view-pin-symbolic", css_classes=["flat", "circular"],
                                           active=self._pin_filter,
                                           tooltip_text="Show only pinned notes")
        self.pin_toggle.connect("toggled", self._toggle_pin_filter)
        left_box.append(self.pin_toggle)
        row.set_start_widget(left_box)
        self.record_button = Gtk.Button(css_classes=["record-button", "circular"], tooltip_text="Record (Ctrl+R)")
        self.record_button.connect("clicked", lambda *_: self.toggle_recording())
        row.set_center_widget(self.record_button)
        self.split_button = Gtk.Button(icon_name="edit-cut-symbolic", css_classes=["circular", "flat"],
                                       tooltip_text="Split: end this note and start the next (Ctrl+Enter)",
                                       valign=Gtk.Align.CENTER)
        self.split_button.connect("clicked", lambda *_: self.split())
        # Next to the scissors: the auto-split rule, with its badge ("5s", "5m").
        self.auto_button = Gtk.MenuButton(css_classes=["flat"], valign=Gtk.Align.CENTER,
                                          tooltip_text="Auto-split: start a new note by itself")
        self._rebuild_auto_menu()
        split_box = Gtk.Box(spacing=2)
        split_box.append(self.split_button)
        split_box.append(self.auto_button)
        row.set_end_widget(split_box)
        bottom.append(row)
        self.waveform = Waveform(style=self.settings.waveform_style)
        bottom.append(self.waveform)
        self.state_label = Gtk.Label(label="Not recording", css_classes=["dim-label"])
        bottom.append(self.state_label)
        self.view.add_bottom_bar(bottom)

        self._actions()
        self._update_record_ui()

    def _actions(self):
        copy = Gio.SimpleAction.new_stateful("copy-when-done", None, GLib.Variant.new_boolean(self.settings.copy_when_done))
        copy.connect("change-state", self._toggle_setting, "copy_when_done")
        self.add_action(copy)
        auto = Gio.SimpleAction.new_stateful("auto-split", GLib.VariantType.new("s"),
                                             GLib.Variant.new_string(self.settings.auto_split.key))
        auto.connect("change-state", self._set_auto_split)
        self.add_action(auto)
        custom_split = Gio.SimpleAction.new("auto-split-custom", None)
        custom_split.connect("activate", self._ask_auto_split_seconds)
        self.add_action(custom_split)
        rec = Gio.SimpleAction.new_stateful("record-on-open", None, GLib.Variant.new_boolean(self.settings.record_on_open))
        rec.connect("change-state", self._toggle_setting, "record_on_open")
        self.add_action(rec)
        sep = Gio.SimpleAction.new_stateful("separate-speakers", None,
                                           GLib.Variant.new_boolean(self.settings.separate_speakers))
        sep.connect("change-state", self._toggle_separate_speakers)
        self.add_action(sep)
        for name, fn in [("preferences", self._preferences), ("open-folder", self._open_folder), ("about", self._about), ("shortcuts", self._shortcuts),
                         ("record", lambda *_: self.toggle_recording()), ("split", lambda *_: self.split()),
                         ("search", lambda *_: self.search_button.set_active(not self.search_button.get_active()))]:
            a = Gio.SimpleAction.new(name, None)
            a.connect("activate", fn)
            self.add_action(a)
        app = self.get_application()
        app.set_accels_for_action("win.record", ["<Ctrl>r"])
        app.set_accels_for_action("win.split", ["<Ctrl>Return"])
        app.set_accels_for_action("win.search", ["<Ctrl>f"])
        app.set_accels_for_action("window.close", ["<Ctrl>w", "<Ctrl>q"])

    def _set_auto_split(self, action, value):
        action.set_state(value)
        self._apply_auto_split(autosplit.from_key(value.get_string(), self.settings.custom_auto_split_seconds))

    def _apply_auto_split(self, mode: autosplit.AutoSplit):
        self.settings.auto_split = mode
        self.session.auto_split = mode
        self._update_auto_button()
        action = self.lookup_action("auto-split")
        if action is not None and action.get_state().get_string() != mode.key:
            action.set_state(GLib.Variant.new_string(mode.key))

    def _rebuild_auto_menu(self):
        """The presets as a radio group, and one item for any number of seconds."""
        current = self.settings.auto_split
        menu = Gio.Menu()
        section = Gio.Menu()
        for mode in autosplit.CHOICES:
            section.append(mode.label, f"win.auto-split::{mode.key}")
        menu.append_section("Auto-split", section)

        custom = self.settings.custom_auto_split_seconds or autosplit.DEFAULT_CUSTOM_SECONDS
        item = Gio.MenuItem.new(
            f"After {custom} s of silence…" if current.key == autosplit.CUSTOM else "Any number of seconds…",
            "win.auto-split-custom")
        if current.key == autosplit.CUSTOM:
            item.set_icon(Gio.ThemedIcon.new("object-select-symbolic"))
        more = Gio.Menu()
        more.append_item(item)
        menu.append_section(None, more)
        self.auto_button.set_menu_model(menu)

    def _ask_auto_split_seconds(self, *_):
        """Any number of seconds, not just the presets."""
        current = self.settings.auto_split
        start = current.silence_seconds if current.key == autosplit.CUSTOM else \
            (self.settings.custom_auto_split_seconds or autosplit.DEFAULT_CUSTOM_SECONDS)
        dialog = Adw.AlertDialog(heading="New note after a pause",
                                 body="How many seconds of silence should end this note and start "
                                      "the next one? A note with nothing said in it is never split off.")
        spin = Gtk.SpinButton.new_with_range(1, autosplit.MAX_CUSTOM_SECONDS, 1)
        spin.set_value(start)
        spin.set_activates_default(True)
        spin.set_halign(Gtk.Align.CENTER)
        dialog.set_extra_child(spin)
        dialog.add_response("cancel", "Cancel")
        dialog.add_response("set", "Set")
        dialog.set_response_appearance("set", Adw.ResponseAppearance.SUGGESTED)
        dialog.set_default_response("set")
        dialog.set_close_response("cancel")
        dialog.connect("response", self._auto_split_seconds_chosen, spin)
        dialog.present(self)

    def _auto_split_seconds_chosen(self, _dialog, response, spin):
        if response == "set":
            self._apply_auto_split(autosplit.custom(spin.get_value()))

    def _update_auto_button(self):
        mode = self.settings.auto_split
        self.auto_button.set_label(mode.badge or "Auto")
        self.auto_button.set_tooltip_text(f"Auto-split: {mode.label.lower()}")
        self._rebuild_auto_menu()

    def _toggle_setting(self, action, value, attr):
        action.set_state(value)
        setattr(self.settings, attr, value.get_boolean())

    def _toggle_pin_filter(self, button):
        self._pin_filter = button.get_active()
        self.refresh()

    def _toggle_separate_speakers(self, action, value):
        action.set_state(value)
        self._apply_separate_speakers(value.get_boolean())

    def _apply_separate_speakers(self, on: bool):
        """Persists the setting and tells the session; the menu checkbox and the
        Preferences switch both follow it. Nothing is labelled in a note already
        being recorded: it applies from the next one."""
        if on == self.settings.separate_speakers:
            return
        self.settings.separate_speakers = on
        self.session.set_separate_speakers(on)
        action = self.lookup_action("separate-speakers")
        if action is not None and action.get_state().get_boolean() != on:
            action.set_state(GLib.Variant.new_boolean(on))
        self.toast("Separate speakers: on. Applies from the next note" if on
                   else "Separate speakers: off")

    def _speakers_switched(self, switch, _pspec):
        self._apply_separate_speakers(switch.get_active())

    # --- the final pass (Qwen3-ASR) -----------------------------------------

    def _final_pass_switched(self, switch, _pspec):
        self._apply_final_pass(switch.get_active())

    def _apply_final_pass(self, on: bool):
        """Persists the setting and tells the session, live — the next note that
        finishes is polished. Turning it on with the model missing starts the
        one-off download; the polish path itself never downloads anything."""
        if on == self.settings.final_pass:
            return
        self.settings.final_pass = on
        if getattr(self, "session", None) is not None:
            self.session.final_pass = on
        decision = finalpass_ui.toggle(on, models.final_pass_installed())
        self.toast(decision.message)
        if decision.download:
            self._download_final_pass()

    def _download_final_pass(self):
        """The one place this model is ever fetched: a worker with progress in the
        banner and the row, and a partial folder discarded on failure (a model
        without its `.complete` stamp is downloaded again from scratch)."""
        if self._polish_progress is not None or models.final_pass_installed():
            if self._polish_progress is None:
                self.toast("Final pass model already downloaded")
            return
        cancel = threading.Event()
        self._polish_cancel = cancel
        self._polish_error = ""
        self._polish_progress = 0.0
        size = models.FINAL_PASS.size_mb
        self.polish_banner.set_title(f"Downloading the final pass model (~{size} MB)…")
        self.polish_banner.set_revealed(True)
        self._update_polish_row()

        def work():
            try:
                models.install_final_pass(lambda p: GLib.idle_add(self._polish_downloaded, p), cancel)
                GLib.idle_add(self._polish_download_finished, None)
            except Exception as e:  # noqa: BLE001 — a failed download must not take the app down
                GLib.idle_add(self._polish_download_finished, str(e) or e.__class__.__name__)

        threading.Thread(target=work, name="final-pass-download", daemon=True).start()

    def _polish_downloaded(self, progress: float):
        if self._polish_progress is None:  # cancelled while this was in flight
            return False
        self._polish_progress = progress
        self.polish_banner.set_title(f"Downloading the final pass model… {finalpass_ui.percent(progress)}%")
        self._update_polish_row()
        return False

    def _polish_download_finished(self, error):
        cancelled = self._polish_cancel is not None and self._polish_cancel.is_set()
        self._polish_progress = None
        self._polish_cancel = None
        self._polish_error = "" if cancelled else (error or "")
        self.polish_banner.set_revealed(False)
        self._update_polish_row()
        if cancelled:
            return False  # the window is closing: nothing to say about it
        if error:
            # The switch stays on: the note that just finished keeps its live
            # text, and the next one is polished once the model is there.
            self.toast(f"The final pass model isn't available: {error}")
        else:
            self.toast("Final pass model ready")
        return False

    def _update_polish_row(self):
        if self._polish_row is None:
            return
        info = finalpass_ui.model_row(models.final_pass_installed(), self._polish_progress,
                                     self._polish_error)
        self._polish_row.set_title(info.title)
        self._polish_row.set_subtitle(info.subtitle)
        self._polish_row.set_sensitive(info.sensitive)

    def _model_popover(self) -> Gtk.Popover:
        pop = Gtk.Popover()
        box = Gtk.ListBox(selection_mode=Gtk.SelectionMode.NONE, css_classes=["boxed-list"],
                          margin_top=6, margin_bottom=6, margin_start=6, margin_end=6)
        self._model_rows = {}
        for choice in models.CHOICES:
            row = Adw.ActionRow(title=choice.display_name, activatable=True, use_markup=False)
            check = Gtk.Image(icon_name="object-select-symbolic")
            row.add_suffix(check)
            row.connect("activated", self._pick_model, choice, pop)
            box.append(row)
            self._model_rows[choice.key] = (row, check)
        scroller = Gtk.ScrolledWindow(child=box, propagate_natural_height=True, max_content_height=520,
                                      hscrollbar_policy=Gtk.PolicyType.NEVER)
        # A popover sizes to its child's minimum; without this the rows wrap per letter.
        scroller.set_size_request(400, -1)
        pop.set_child(scroller)
        pop.connect("show", lambda *_: self._update_model_rows())
        return pop

    def _update_model_rows(self):
        for choice in models.CHOICES:
            row, check = self._model_rows[choice.key]
            have = "Downloaded" if models.is_installed(choice) else f"~{choice.size_mb} MB download"
            row.set_subtitle(f"{choice.languages} · {have}")
            check.set_visible(choice == self.settings.engine)

    def _pick_model(self, _row, choice, pop):
        pop.popdown()
        if choice == self.settings.engine:
            return
        self.settings.engine = choice
        self.model_button.set_label(choice.short_name)
        self.session.set_engine(choice)

    # --- recording ----------------------------------------------------------

    def toggle_recording(self):
        if self.session.recording:
            self.stop_recording()
        else:
            self.start_recording()

    def start_recording(self):
        if self.session.recording:
            return
        self.part = -1
        self.session.start()
        try:
            self.mic.start()
        except Exception as e:  # noqa: BLE001
            self._mic_failed(str(e))
            return
        self.started_at = time.monotonic()
        self.waveform.start()
        self._update_record_ui()

    def stop_recording(self):
        self.mic.stop()
        self.session.stop()
        self.started_at = None
        self.waveform.stop()
        self._zero_samples = 0
        self.no_mic.set_revealed(False)
        self._update_record_ui()
        self.refresh()

    def split(self):
        if not self.session.recording:
            return
        before = self.session.current_note
        if self.session.split() == before:
            self.toast("Nothing said yet, so nothing to split off")
        self.refresh()

    def _on_frames(self, frames):
        self.session.feed(frames)
        # A real microphone is never exactly zero, even in a silent room.
        silent = not frames.any()
        was = self._zero_samples
        self._zero_samples = was + frames.size if silent else 0
        if was < SILENT_INPUT <= self._zero_samples:
            GLib.idle_add(self.no_mic.set_revealed, True)
        elif not silent and was >= SILENT_INPUT:
            GLib.idle_add(self.no_mic.set_revealed, False)

    def _mic_failed(self, message):
        self.stop_recording()
        self.toast(f"Microphone unavailable: {message}")

    def _update_record_ui(self):
        rec = self.session.recording if hasattr(self, "session") else False
        self.record_button.set_icon_name("media-playback-stop-symbolic" if rec else "media-record-symbolic")
        if rec:
            self.record_button.add_css_class("destructive-action")
            self.record_button.remove_css_class("rec-dot")
            self.view.add_css_class("recording-frame")
            self.state_label.set_label(self._recording_label())
        else:
            self.record_button.remove_css_class("destructive-action")
            self.record_button.add_css_class("rec-dot")
            self.view.remove_css_class("recording-frame")
            self.state_label.set_label("Not recording")
            self.split_label.set_label("")
            self.title.set_subtitle(self._engine_subtitle())
        self.split_button.set_sensitive(rec)

    def _engine_subtitle(self) -> str:
        state, _, message = self.engine_state
        return message if state in ("downloading", "loading", "error") else "Not recording"

    def _recording_label(self) -> str:
        # Right after the state word, so a stalled model is the first thing read
        # rather than something that looks like a quiet room.
        behind = self.session.behind_seconds()
        label = f"Recording · {behind}s behind — click ■ to stop" if behind else "Recording — click ■ to stop"
        if getattr(self.session, "low_input", False):
            # A warning only, never a state change: check the input device or
            # whatever other app is holding the microphone.
            label += " · input very quiet — check input device / other apps using the mic"
        dropped = getattr(self.session, "dropped_utterances", 0) or 0
        if dropped > 0:
            label += f" · dropped {dropped} utterance{'s' if dropped != 1 else ''} (model behind)"
        return label

    def _tick(self):
        self.store.flush_if_due()  # the debounce may delay a write, never swallow one
        if self.started_at is not None:
            behind = self.session.behind_seconds()
            part = f" · part {self.part + 1}" if self.part else ""
            self.title.set_subtitle("● REC" + part + (f" · {behind}s behind" if behind else ""))
            if self.session.recording:
                label = self._recording_label()
                if self.state_label.get_label() != label:
                    self.state_label.set_label(label)
                # Auto-split countdown
                remaining = self.session.seconds_to_split()
                if remaining is not None and remaining > 0:
                    secs = max(0, int(remaining + 0.5))
                    if secs >= 60:
                        self.split_label.set_label(f"split {secs // 60}:{secs % 60:02d}")
                    else:
                        self.split_label.set_label(f"split {secs}s")
                else:
                    self.split_label.set_label("")
            else:
                self.split_label.set_label("")
        else:
            self.split_label.set_label("")
        return True

    def _preview_tick(self):
        if self.session.recording:
            self.session.preview_tick()
        return True

    # --- session events (main loop) ----------------------------------------

    def on_polish_state(self, note_id, state):
        """The polish thread says when it takes a note on and when it lets go.

        "polishing" marks the card, "polished" says so once (the revision that
        landed is the real evidence), and "" — gave up, edited meanwhile, or
        nothing better — clears the mark without a word.
        """
        if state == "polishing":
            self.polishing.add(note_id)
            self.refresh()
            return
        had = note_id in self.polishing
        self.polishing.discard(note_id)
        if had:
            self.refresh()
        if state == "polished":
            self.toast("Polished")

    def on_note_started(self, note_id):
        # Counts parts of this recording, whether split by hand or by auto-split.
        self.part += 1
        self.live[note_id] = ""
        self.refresh()

    def on_segment(self, note_id, text):
        self.live[note_id] = text
        self.preview.pop(note_id, None)
        self.refresh()

    def on_preview(self, note_id, text):
        if text:
            self.preview[note_id] = text
            self.refresh()

    def on_note_finished(self, note_id, text):
        # Only a note just recorded is pasted, not one recovered at startup.
        was_live = self.live.pop(note_id, None) is not None
        self.preview.pop(note_id, None)
        if text and self.settings.copy_when_done:
            self.copy(text, "Copied to clipboard")
        if text and was_live and self.settings.paste_when_done:
            self._paste(text)
        # "Delete audio: immediately" drops the recording the moment it has its text.
        if text and self.settings.cleanup_age(cleanup.DELETE_AUDIO) == cleanup.AGE_BY_KEY["NOW"]:
            note = self.store.get(note_id)
            if note and not note.get("pinned") and note.get("status") == DONE and self.player.playing != note_id:
                self.store.delete_audio(note_id)
        self.refresh()

    # --- automatic clean-up --------------------------------------------------

    def run_cleanup(self):
        """Deletes empty notes, deletes or compresses old audio, per Preferences.
        Runs in the background; compression waits while recording."""
        if self._cleaning:
            return
        ages = {a: self.settings.cleanup_age(a) for a in (cleanup.DELETE_EMPTY, cleanup.DELETE_AUDIO, cleanup.COMPRESS)}
        if all(age == cleanup.OFF for age in ages.values()):
            return
        busy = set(self.live) | {self.session.current_note, self.player.playing} - {None}
        recording = self.session.recording
        self._cleaning = True

        def work():
            changed = 0
            try:
                now = int(time.time() * 1000)
                for n in cleanup.select(self.store.all(), cleanup.DELETE_EMPTY, ages[cleanup.DELETE_EMPTY], now, busy):
                    self.store.delete(n["id"])
                    changed += 1
                # "Immediately" is applied as each note finishes, not to the whole library at once.
                if ages[cleanup.DELETE_AUDIO].key != "NOW":
                    for n in cleanup.select(self.store.all(), cleanup.DELETE_AUDIO, ages[cleanup.DELETE_AUDIO], now, busy):
                        self.store.delete_audio(n["id"])
                        changed += 1
                if not recording:
                    for n in cleanup.select(self.store.all(), cleanup.COMPRESS, ages[cleanup.COMPRESS], now, busy):
                        wav = self.store.audio_path(n)
                        try:
                            out = cleanup.compress(wav)
                        except Exception as e:  # noqa: BLE001 — leave the WAV, try again next time
                            print(f"compress {wav.name}: {e}")
                            continue
                        self.store.update(n["id"], audioFileName=out.name)
                        wav.unlink(missing_ok=True)
                        changed += 1
            finally:
                GLib.idle_add(self._cleanup_done, changed)

        threading.Thread(target=work, name="cleanup", daemon=True).start()

    def _cleanup_done(self, changed):
        self._cleaning = False
        if changed:
            self.refresh()

    def _preferences(self, *_):
        dialog = Adw.PreferencesDialog(title="Preferences")
        page = Adw.PreferencesPage()

        clean = Adw.PreferencesGroup(
            title="Automatic clean-up",
            description="Runs when VoicePad opens and every minute while it's open. Notes still "
                        "recording or being transcribed are never touched. Only notes that still "
                        "have a recording on disk — older notes and imports — are affected: this "
                        "build keeps audio in memory and never writes it.")
        labels = Gtk.StringList.new([a.label for a in cleanup.AGES])
        for action, title, detail in [
            (cleanup.DELETE_EMPTY, "Delete \u201cNo speech detected\u201d notes after",
             "Removes the note and its audio permanently. Pinned notes are kept."),
            (cleanup.DELETE_AUDIO, "Delete recorded files after",
             "Keeps the note and its text; a recording left on disk by an older version is "
             "deleted permanently. Pinned notes keep theirs."),
            (cleanup.COMPRESS, "Compress recorded files after",
             "Shrinks recordings left on disk to about a tenth of their size; notes still play. "
             "Each file is checked before the original is removed."),
        ]:
            row = Adw.ComboRow(title=title, subtitle=detail, model=labels, subtitle_lines=0)
            row.set_selected(cleanup.AGES.index(self.settings.cleanup_age(action)))
            row.connect("notify::selected", self._cleanup_changed, action)
            clean.add(row)
        page.add(clean)

        paste = Adw.PreferencesGroup(title="Paste when done", description=self.PASTE_EXPLAINER)
        switch = Adw.SwitchRow(title="Type finished notes into the app you're using")
        self.paste_button.bind_property("active", switch, "active",
                                        GObject.BindingFlags.BIDIRECTIONAL | GObject.BindingFlags.SYNC_CREATE)
        paste.add(switch)
        page.add(paste)

        speak = Adw.PreferencesGroup(
            title="Speakers",
            description=f"Telling voices apart uses a {speakers.SIZE_MB} MB voice model, downloaded "
                        "once the first time this is switched on. Everything stays on this computer.")
        sep = Adw.SwitchRow(title="Separate speakers",
                            subtitle="Label each voice in a new note \u201cSpeaker 1:\u201d, \u201cSpeaker 2:\u201d… "
                                     "A note with only one voice reads as before. Applies from the next note.")
        sep.set_active(self.settings.separate_speakers)
        sep.connect("notify::active", self._speakers_switched)
        speak.add(sep)
        page.add(speak)

        polish = Adw.PreferencesGroup(
            title="Final pass",
            description="Each finished note is transcribed again with Qwen3-ASR 0.6B, in the "
                        "background, for accuracy: the better text is added as a FINAL_PASS "
                        "revision and the live text is never replaced, so a note the model "
                        f"misreads keeps what it had. The model is a ~{models.FINAL_PASS.size_mb} MB "
                        "download, fetched once and then used offline. Audio never reaches the "
                        "disk: the samples are held in memory for the life of the note, and the "
                        "polish runs the moment the note is done.")
        fp = Adw.SwitchRow(title="Transcribe finished notes again",
                           subtitle="Qwen3-ASR reads the whole recording once it has stopped and "
                                    "appends a corrected revision. A note corrected by hand keeps "
                                    "your words. Applies from the next note.")
        fp.set_active(self.settings.final_pass)
        fp.connect("notify::active", self._final_pass_switched)
        polish.add(fp)
        row = Adw.ActionRow(activatable=True)
        row.connect("activated", lambda *_: self._download_final_pass())
        polish.add(row)
        self._polish_row = row
        self._update_polish_row()
        page.add(polish)

        vis = Adw.PreferencesGroup(
            title="Visualizer",
            description="The animated bar that shows your voice level during recording.")
        viz_labels = Gtk.StringList.new(["Level bar (simple)", "Spectrum analyser (detailed)"])
        viz_row = Adw.ComboRow(title="Style", subtitle="How the microphone level is shown",
                               model=viz_labels, subtitle_lines=0)
        current = self.settings.waveform_style
        viz_row.set_selected(0 if current == "level" else 1)
        viz_row.connect("notify::selected", self._visualizer_changed)
        vis.add(viz_row)
        page.add(vis)

        dialog.add(page)

        # The row belongs to this dialog: a download in flight outlives it, and
        # must not paint into a widget that is gone.
        def forget_row(*_):
            if self._polish_row is row:
                self._polish_row = None

        dialog.connect("closed", forget_row)
        dialog.present(self)

    def _cleanup_changed(self, row, _pspec, action):
        self.settings.set_cleanup_age(action, cleanup.AGES[row.get_selected()])
        self.run_cleanup()

    def _visualizer_changed(self, row, _pspec):
        style = "level" if row.get_selected() == 0 else "spectrum"
        self.settings.waveform_style = style
        self.waveform.set_style(style)

    # --- paste when done ----------------------------------------------------

    PASTE_EXPLAINER = (
        f"To paste a finished note into the app you're using, {APP_NAME} has to type it there.\n\n"
        f"{APP_NAME} is a Flatpak, sandboxed away from your other windows, and on Wayland no app can send "
        "keystrokes to another window, or put text on the clipboard while it's in the background. "
        "The one supported way through the sandbox is GNOME's Remote Desktop portal, so GNOME will "
        f"next ask whether {APP_NAME} may control this computer remotely.\n\n"
        f"{APP_NAME} asks for the keyboard only: no screen sharing and no mouse. It types each finished "
        "note followed by a space, and nothing else. GNOME remembers your answer. Turn the button off "
        f"to stop; flatpak permission-reset {APP_ID} revokes it."
    )

    def _toggle_paste(self, button):
        on = button.get_active()
        if on and not self.typist.connected and not self.settings.paste_token:
            # First time: say why a remote-desktop prompt is about to appear.
            dialog = Adw.AlertDialog(heading="Let VoicePad type into other apps?", body=self.PASTE_EXPLAINER)
            dialog.add_response("cancel", "Cancel")
            dialog.add_response("continue", "Continue")
            dialog.set_response_appearance("continue", Adw.ResponseAppearance.SUGGESTED)
            dialog.set_default_response("continue")
            dialog.set_close_response("cancel")
            dialog.connect("response", self._paste_explained)
            dialog.present(self)
            return
        self._set_paste(on)

    def _paste_explained(self, _dialog, response):
        if response == "continue":
            self._set_paste(True)
        else:
            self.paste_button.set_active(False)

    def _set_paste(self, on: bool):
        self.settings.paste_when_done = on
        if on:
            if not self.typist.connected:
                self.typist.connect(self._paste_connected)
            else:
                self.toast("Paste when done: on")
        else:
            self.typist.close()
            self.toast("Paste when done: off")

    def _update_paste_button(self):
        """Accent colour while on, plain while off, so the state is visible at a glance."""
        if self.paste_button.get_active():
            self.paste_button.add_css_class("toggle-on")
            self.paste_button.set_tooltip_text("Paste into app is ON: each finished note is typed "
                                               "into the window you're using. Click to turn off.")
        else:
            self.paste_button.remove_css_class("toggle-on")
            self.paste_button.set_tooltip_text("Paste into app is off. Click to type each finished "
                                               "note into the window you're using.")

    def _update_copy_button(self):
        """Accent colour while on, plain while off."""
        if self.copy_button.get_active():
            self.copy_button.add_css_class("toggle-on")
            self.copy_button.set_tooltip_text("Auto-copy is ON: each finished note goes to the "
                                             "clipboard. Click to turn off.")
        else:
            self.copy_button.remove_css_class("toggle-on")
            self.copy_button.set_tooltip_text("Auto-copy is off. Click to copy each finished "
                                             "note to the clipboard.")

    def _paste_connected(self, error):
        if error:
            self.paste_button.set_active(False)
            self.toast(f"Paste when done is off: {error}")
        elif self.paste_button.get_active():
            self.toast("Paste when done: on. Finished notes will be typed into the app you're using")

    def _paste(self, text: str):
        if self.is_active():
            # Typing would land in VoicePad itself.
            self.toast(f"Not pasted: {APP_NAME} has the focus")
            return
        if self.typist.connected:
            self.typist.type_text(text + " ")
        else:
            self.typist.connect(lambda err: self._paste_connected(err) if err else self.typist.type_text(text + " "))

    def on_engine_state(self, state, progress, message):
        self.engine_state = (state, progress, message)
        if state == "downloading":
            self.banner.set_title(message)
            self.banner.set_button_label(None)
            self.banner.set_revealed(True)
        elif state == "error":
            self.banner.set_title(message)
            self.banner.set_button_label("Retry")
            self.banner.set_revealed(True)
        else:
            self.banner.set_revealed(False)
        if not self.session.recording:
            self.title.set_subtitle(self._engine_subtitle())

    # --- notes list ---------------------------------------------------------

    def _on_search(self, entry):
        self.query = entry.get_text().strip().lower()
        self.refresh()

    def refresh(self):
        at_bottom = self._at_bottom()
        # Rebuilding destroys a focused (selectable) label; park focus first.
        focus = self.get_focus()
        if focus is not None and focus.is_ancestor(self.list_box):
            self.record_button.grab_focus()
        child = self.list_box.get_first_child()
        while child:
            nxt = child.get_next_sibling()
            self.list_box.remove(child)
            child = nxt
        notes = self.store.all()
        if self._pin_filter:
            notes = [n for n in notes if n.get("pinned")]
        notes.sort(key=lambda n: n["createdAt"])
        shown = 0
        group = None
        for n in notes:
            live = n["id"] in self.live
            text = self.live[n["id"]] if live else (current_text(n) or n.get("partialText") or "")
            if self.query and self.query not in text.lower() and self.query not in self._when_text(n):
                continue
            divider = "Pinned" if n.get("pinned") else dates.day_label(n["createdAt"])
            if divider != group:
                self.list_box.append(self._day_divider(divider))
                group = divider
            self.list_box.append(self._note_card(n, text, live))
            shown += 1
        self.stack.set_visible_child_name("notes" if shown else "empty")
        if self._pin_filter and not shown:
            self.empty.set_title("No pinned notes")
            self.empty.set_description("Pin a note and it'll appear here.")
        elif self.query and not shown:
            self.empty.set_title("No matches")
            self.empty.set_description(None)
        elif not shown:
            self.empty.set_title("Say something")
            self.empty.set_description("Speech is transcribed on this computer as you talk. "
                                       "Pauses split it into sentences; nothing leaves the device.")
        if at_bottom and not self.query:
            GLib.idle_add(self._scroll_to_bottom)

    @staticmethod
    def _when_text(n: dict) -> str:
        """What the note's date reads, in either form, for search."""
        created = n["createdAt"]
        return f"{dates.relative(created)} {dates.absolute(created)} {dates.day_label(created)}".lower()

    def _day_divider(self, label: str) -> Gtk.Widget:
        """An interstitial between days: the date on the left, a rule to the right."""
        row = Gtk.Box(spacing=10, margin_top=8, margin_bottom=2, margin_start=2, margin_end=2)
        row.append(Gtk.Label(label=label, xalign=0, css_classes=["day-divider"]))
        row.append(Gtk.Separator(orientation=Gtk.Orientation.HORIZONTAL, hexpand=True,
                                 valign=Gtk.Align.CENTER))
        return row

    def _at_bottom(self) -> bool:
        adj = self.scroller.get_vadjustment()
        return adj.get_value() + adj.get_page_size() >= adj.get_upper() - 40

    def _scroll_to_bottom(self):
        adj = self.scroller.get_vadjustment()
        adj.set_value(adj.get_upper())

    def _note_card(self, n: dict, text: str, live: bool) -> Gtk.Widget:
        card = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6, css_classes=["card", "note"])
        if live:
            card.add_css_class("live")
        label = Gtk.Label(label=text, wrap=True, xalign=0, css_classes=["text"],
                          wrap_mode=Pango.WrapMode.WORD_CHAR)
        if text and not live:
            # Click anywhere on a finished note to copy it (buttons keep their own clicks).
            click = Gtk.GestureClick(button=Gdk.BUTTON_PRIMARY)
            click.connect("released", lambda g, n_press, *_: n_press == 1 and self.copy(text, "Copied"))
            card.add_controller(click)
            card.set_cursor_from_name("pointer")
            label.set_tooltip_text("Click to copy")
        if text:
            card.append(label)
        preview = self.preview.get(n["id"]) if live else None
        if preview:
            card.append(Gtk.Label(label=preview, wrap=True, xalign=0, css_classes=["preview"]))
        if live and not text and not preview:
            card.append(Gtk.Label(label="Listening…", xalign=0, css_classes=["preview"]))
        elif not live and not text and n.get("status") == DONE:
            card.append(Gtk.Label(label="No speech detected", xalign=0, css_classes=["preview"]))

        status = n.get("status")
        # Relative on the card (the divider above gives the day), with the exact
        # time in the tooltip.
        bits = [dates.relative(n["createdAt"])]
        if n.get("durationSeconds"):
            bits.append(_fmt_duration(n["durationSeconds"]))
        revs = n.get("revisions") or []
        if revs and revs[-1].get("source") == "EDIT":
            bits.append("edited")
        elif revs and revs[-1].get("engine"):
            bits.append(revs[-1]["engine"])
        if n["id"] in self.polishing:
            bits.append(finalpass_ui.POLISHING)
        if live and status == RECORDING:
            bits.append("recording")
        elif status in (PENDING, IN_PROGRESS) or (live and status != DONE):
            bits.append("transcribing…")
        elif status == FAILED:
            bits.append("failed — " + (n.get("lastError") or "will retry"))
        footer = Gtk.Box(spacing=4)
        footer.append(Gtk.Label(label=" · ".join(bits), xalign=0, hexpand=True, wrap=True, css_classes=["meta"],
                                tooltip_text=dates.absolute(n["createdAt"])))

        if not live:
            if text:
                copy = Gtk.Button(icon_name="edit-copy-symbolic", css_classes=["flat", "circular"], tooltip_text="Copy")
                copy.connect("clicked", lambda *_: self.copy(text, "Copied"))
                footer.append(copy)
            if text or status == DONE:
                edit = Gtk.Button(icon_name="document-edit-symbolic", css_classes=["flat", "circular"],
                                  tooltip_text="Edit")
                edit.connect("clicked", lambda *_, nid=n["id"]: self._edit(nid))
                footer.append(edit)
            pinned = bool(n.get("pinned"))
            pin = Gtk.ToggleButton(icon_name="view-pin-symbolic", active=pinned, css_classes=["flat", "circular"],
                                   tooltip_text="Unpin" if pinned else "Pin to the top")
            pin.connect("toggled", lambda *_, nid=n["id"]: self._pin(nid))
            footer.append(pin)
            audio = self.store.audio_path(n)
            if audio and audio.exists():
                playing = self.player.playing == n["id"]
                play = Gtk.Button(icon_name="media-playback-stop-symbolic" if playing else "media-playback-start-symbolic",
                                  css_classes=["flat", "circular"], tooltip_text="Stop" if playing else "Play")
                play.connect("clicked", self._play, n["id"], str(audio))
                footer.append(play)
            more = Gtk.MenuButton(icon_name="view-more-symbolic", css_classes=["flat", "circular"], tooltip_text="More")
            menu = Gio.Menu()
            group = Gio.SimpleActionGroup()
            items = []
            original = next((r for r in revs if r.get("source") in ("TRANSCRIPTION", "RETRANSCRIPTION")), None)
            if revs and revs[-1].get("source") == "EDIT" and original:
                items.append(("restore", "Restore the transcribed text", self._restore))
            items.append(("delete", "Delete", self._delete))
            for name, title, fn in items:
                a = Gio.SimpleAction.new(name, None)
                a.connect("activate", lambda *_a, fn=fn, nid=n["id"]: fn(nid))
                group.add_action(a)
                menu.append(title, f"note.{name}")
            more.insert_action_group("note", group)
            more.set_menu_model(menu)
            footer.append(more)
        card.append(footer)
        return card

    def _play(self, _button, nid, path):
        if self.player.playing == nid:
            self.player.stop()
        else:
            self.player.play(path, nid)
        self.refresh()

    def _pin(self, nid):
        n = self.store.get(nid)
        pinned = not n.get("pinned")
        self.store.update(nid, pinned=pinned, pinnedAt=int(time.time() * 1000) if pinned else None)
        self.refresh()

    def _edit(self, nid):
        """Opens the note's text for correcting; saving keeps the old text as a revision."""
        note = self.store.get(nid)
        if note is None:
            return
        dialog = Adw.Dialog(title="Edit note", content_width=520, content_height=360)
        buffer = Gtk.TextBuffer(text=current_text(note) or note.get("partialText") or "")
        view = Gtk.TextView(buffer=buffer, wrap_mode=Gtk.WrapMode.WORD_CHAR, top_margin=12, bottom_margin=12,
                            left_margin=12, right_margin=12, css_classes=["text"])

        def save(*_):
            text = buffer.get_text(buffer.get_start_iter(), buffer.get_end_iter(), False).strip()
            dialog.close()
            if text != current_text(note):
                self.store.add_revision(nid, text, "EDIT")
                self.refresh()
                self.toast("Note saved")
            return True

        keys = Gtk.EventControllerKey()
        keys.connect("key-pressed", lambda _c, key, _code, mods: save() if key in (Gdk.KEY_Return, Gdk.KEY_KP_Enter)
                     and mods & Gdk.ModifierType.CONTROL_MASK else False)
        view.add_controller(keys)
        header = Adw.HeaderBar(show_end_title_buttons=False, show_start_title_buttons=False)
        cancel = Gtk.Button(label="Cancel")
        cancel.connect("clicked", lambda *_: dialog.close())
        header.pack_start(cancel)
        save_button = Gtk.Button(label="Save", css_classes=["suggested-action"], tooltip_text="Save (Ctrl+Enter)")
        save_button.connect("clicked", save)
        header.pack_end(save_button)
        tv = Adw.ToolbarView(content=Gtk.ScrolledWindow(child=view, vexpand=True))
        tv.add_top_bar(header)
        dialog.set_child(tv)
        dialog.set_focus(view)
        dialog.present(self)

    def _restore(self, nid):
        note = self.store.get(nid)
        revs = (note or {}).get("revisions") or []
        latest = next((r for r in reversed(revs) if r.get("source") in ("TRANSCRIPTION", "RETRANSCRIPTION")), None)
        if latest:
            self.store.add_revision(nid, latest["text"], "RESTORE", latest.get("engine"), latest.get("language"))
            self.refresh()
            self.toast("Transcribed text restored")

    def _delete(self, nid):
        if self.player.playing == nid:
            self.player.stop()
        self.store.delete(nid)
        self.refresh()
        self.toast("Note deleted")

    # --- misc ---------------------------------------------------------------

    def copy(self, text: str, message: str):
        self.get_clipboard().set_content(Gdk.ContentProvider.new_for_value(text))
        self.toast(message)

    def toast(self, message: str):
        self.toasts.add_toast(Adw.Toast(title=message, timeout=2))

    def _open_folder(self, *_):
        Gtk.FileLauncher.new(Gio.File.new_for_path(str(paths.data_dir()))).launch(self, None, None, None)

    def _about(self, *_):
        Adw.AboutDialog(
            application_name=APP_NAME, application_icon=APP_ID, version=VERSION,
            developer_name="Stephen Komae", website="https://github.com/skomae/voicepad",
            comments="On-device voice notes. Speech is transcribed on this computer with sherpa-onnx "
                     "(Parakeet, SenseVoice, Whisper); audio and text never leave it.",
            license_type=Gtk.License.UNKNOWN,
        ).present(self)

    def _shortcuts(self, *_):
        dialog = Adw.Dialog(title="Keyboard shortcuts", content_width=360)
        group = Adw.PreferencesGroup(margin_top=12, margin_bottom=18, margin_start=18, margin_end=18)
        for keys, what in [("Ctrl+R", "Record / stop"), ("Ctrl+Enter", "Split"), ("Ctrl+F", "Search notes"),
                           ("Ctrl+Q", "Quit")]:
            row = Adw.ActionRow(title=what)
            row.add_suffix(Gtk.Label(label=keys, css_classes=["dim-label"]))
            group.add(row)
        tv = Adw.ToolbarView(content=group)
        tv.add_top_bar(Adw.HeaderBar())
        dialog.set_child(tv)
        dialog.present(self)

    def _on_close(self, *_):
        """Stops recording and lets the last transcription finish before quitting;
        anything unfinished is picked up again at the next launch."""
        app = self.get_application()
        if self.session.recording:
            self.stop_recording()
        if self._polish_cancel is not None:
            # Stops the download between two archive entries instead of leaving
            # it to be killed mid-write; a partial folder has no `.complete`
            # stamp, so the next attempt fetches it again from scratch.
            self._polish_cancel.set()
        self.player.stop()
        self.typist.close()
        app.hold()
        self.set_visible(False)

        def finish():
            done = threading.Event()
            threading.Thread(target=lambda: (_wait_idle(self.session), done.set()), daemon=True).start()
            done.wait(timeout=15)
            GLib.idle_add(lambda: (app.release(), app.quit()))

        threading.Thread(target=finish, daemon=True).start()
        return False

    def _on_window_key(self, _controller, keyval, _keycode, state):
        """Spacebar toggles recording when no text widget is focused."""
        if keyval == Gdk.KEY_space:
            focus = self.get_focus()
            if not isinstance(focus, (Gtk.Entry, Gtk.SearchEntry, Gtk.TextView, Gtk.PasswordEntry)):
                self.toggle_recording()
                return True
        return False


class VoicePadApp(Adw.Application):
    def __init__(self):
        super().__init__(application_id=APP_ID, flags=Gio.ApplicationFlags.DEFAULT_FLAGS)
        self.connect("activate", self._activate)

    def _activate(self, *_):
        win = self.get_active_window()
        if win is None:
            provider = Gtk.CssProvider()
            provider.load_from_string(CSS)
            Gtk.StyleContext.add_provider_for_display(Gdk.Display.get_default(), provider,
                                                      Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
            win = VoicePadWindow(self)
            shot = os.environ.get("VOICEPAD_SCREENSHOT")
            if shot:  # development aid: "a.png:3,b.png:9" saves each, then closes
                for item in shot.split(","):
                    path, _, delay = item.partition(":")
                    GLib.timeout_add(int(float(delay or 5) * 1000), _screenshot, win, path)
                last = max(float(i.partition(":")[2] or 5) for i in shot.split(","))
                GLib.timeout_add(int(last * 1000) + 500, lambda: win.close() and False)
        win.present()


def _screenshot(win: Gtk.Widget, path: str):
    paintable = Gtk.WidgetPaintable.new(win)
    w, h = win.get_width(), win.get_height()
    snap = Gtk.Snapshot()
    paintable.snapshot(snap, w, h)
    node = snap.to_node()
    if node is not None:
        win.get_native().get_renderer().render_texture(node, None).save_to_png(path)
    return False


def run(argv) -> int:
    return VoicePadApp().run(argv)
