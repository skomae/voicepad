"""Entry point. `voicepad` opens the app — the GTK window where PyGObject is
installed (the Flatpak), the terminal app otherwise; `voicepad --feed FILE.wav`
pushes a 16 kHz WAV through the exact live path (frames → VAD → commits →
note) with no window or microphone, and prints the note."""

import argparse
import json
import sys
import time
from pathlib import Path

from . import APP_NAME, SAMPLE_RATE, VERSION, autosplit, models


def feed(path: str, model_key: str, split_at: list[float], auto_split: str,
         separate: bool = False, auto_split_seconds: int | None = None,
         language: str = "", dictionary_enabled: bool = False,
         audio_prefilter: bool = True) -> int:
    import numpy as np

    from .notes import NoteStore, read_wav
    from .session import PREVIEW_SECONDS, Listener, Session

    class Printer(Listener):
        shown = -1

        def on_engine_state(self, state, progress, message):
            if state == "downloading":
                if int(progress * 10) == self.shown:
                    return
                self.shown = int(progress * 10)
            print(f"[model] {message}", file=sys.stderr)

        def on_preview(self, note_id, text):
            print(f"[live]  {text}", file=sys.stderr)

        def on_segment(self, note_id, text, full_text=None):
            print(f"[text]  {text}", file=sys.stderr)

    choice = models.BY_KEY[model_key]
    store = NoteStore()
    session = Session(store, choice, str(models.ensure_vad()), Printer(), language=language,
                      dictionary_enabled=dictionary_enabled,
                      audio_prefilter=audio_prefilter)
    if separate:
        session.set_separate_speakers(True)
    session.wait_idle()  # models ready before the clock starts
    session.auto_split = autosplit.from_key(auto_split, auto_split_seconds)
    started_ids: list[str] = []
    session.listener.on_note_started = started_ids.append
    samples = read_wav(Path(path))
    started = time.monotonic()
    ids = [session.start()]
    block = SAMPLE_RATE // 10
    next_tick = PREVIEW_SECONDS * SAMPLE_RATE
    splits = sorted(int(s * SAMPLE_RATE) for s in split_at)
    for at in range(0, samples.size, block):
        session.feed(np.ascontiguousarray(samples[at : at + block]))
        if at >= next_tick:
            session.preview_tick()
            next_tick += PREVIEW_SECONDS * SAMPLE_RATE
        if splits and at + block >= splits[0]:
            splits.pop(0)
            new = session.split()
            if new != ids[-1]:
                ids.append(new)
            print(f"[split] at {(at + block) / SAMPLE_RATE:.1f} s", file=sys.stderr)
    session.stop()
    if not session.wait_idle(timeout=30):
        print("[error] transcription did not finish within 30 s", file=sys.stderr)
        store.close()
        return 1
    store.close()  # the process ends here: flush what the debounce still holds
    notes = [store.get(i) for i in dict.fromkeys(ids + started_ids)]
    notes = [n for n in notes if n]
    print(f"[done]  {samples.size / SAMPLE_RATE:.1f} s of audio in {time.monotonic() - started:.1f} s", file=sys.stderr)
    if not notes:
        # No speech was found: the empty note was dropped; still emit valid JSON.
        print("[]")
        return 1
    print(json.dumps(notes if len(notes) > 1 else notes[0], ensure_ascii=False, indent=2))
    return 0 if all(n and n.get("revisions") for n in notes) else 1


def _terminal() -> bool:
    """Running attached to a terminal, so a TUI can take the screen."""
    try:
        return sys.stdin.isatty() and sys.stdout.isatty()
    except (AttributeError, ValueError):
        return False


def _window_available() -> bool:
    try:
        import gi  # noqa: F401
        return True
    except Exception:  # noqa: BLE001
        return False


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(prog="voicepad", description="On-device voice notes.")
    parser.add_argument("--feed", metavar="WAV", help="transcribe a 16 kHz WAV through the live pipeline, no UI")
    parser.add_argument("--tui", action="store_true",
                        help="the terminal app (record, live preview, notes); the default without a window")
    parser.add_argument("--model", default=None, choices=list(models.BY_KEY), help="speech model for --feed")
    parser.add_argument("--split-at", type=float, action="append", default=[], metavar="SECONDS",
                        help="with --feed: press Split at this point in the file (repeatable)")
    parser.add_argument("--auto-split", default="OFF", choices=list(autosplit.BY_KEY) + [autosplit.CUSTOM],
                        help="with --feed: auto-split rule (default OFF)")
    parser.add_argument("--auto-split-seconds", type=int, metavar="N",
                        help="with --feed: split after N s of silence (any number, e.g. 7)")
    parser.add_argument("--language", default=None, metavar="CODE",
                        help="language to listen for (en, zh, ja, ko, yue; empty = auto)")
    parser.add_argument("--speakers", action="store_true",
                        help="with --feed: separate speakers (\"Speaker 1:\", \"Speaker 2:\"…)")
    parser.add_argument("--version", action="version", version=f"{APP_NAME} {VERSION}")
    args, rest = parser.parse_known_args(argv)
    # Bare `voicepad` in a terminal without the GTK window (a Homebrew or pip
    # install) is the terminal app: that is the only UI such an install has.
    if args.tui or (args.feed is None and _terminal() and not _window_available()):
        try:
            from .tui import run_tui
        except ImportError:
            print("The terminal app needs Textual: pip install 'voicepad-cli[tui]'", file=sys.stderr)
            return 2
        return run_tui(feed=args.feed)
    if args.feed:
        from .settings import Settings
        rule = autosplit.CUSTOM if args.auto_split_seconds is not None else args.auto_split
        settings = Settings()
        return feed(args.feed, args.model or settings.engine.key, args.split_at, rule,
                    args.speakers, args.auto_split_seconds,
                    args.language if args.language is not None else settings.language,
                    settings.dictionary_enabled, settings.audio_prefilter)
    try:
        from .window import run
    except (ImportError, ValueError):
        print("VoicePad's window needs Linux (GTK 4 / libadwaita, the Flatpak).\n"
              "Run `voicepad` in a terminal for the terminal app, or transcribe a\n"
              "file: voicepad --feed FILE.wav", file=sys.stderr)
        return 2
    return run([sys.argv[0], *rest])


if __name__ == "__main__":
    sys.exit(main())
