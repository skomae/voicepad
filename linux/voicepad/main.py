"""Entry point. `voicepad` opens the app; `voicepad --feed FILE.wav` pushes a
16 kHz WAV through the exact live path (frames → VAD → commits → note) with
no window or microphone, and prints the note."""

import argparse
import json
import sys
import time
from pathlib import Path

from . import SAMPLE_RATE, VERSION, autosplit, models


def feed(path: str, model_key: str, split_at: list[float], auto_split: str) -> int:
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

        def on_segment(self, note_id, text):
            print(f"[text]  {text}", file=sys.stderr)

    choice = models.BY_KEY[model_key]
    store = NoteStore()
    session = Session(store, choice, str(models.ensure_vad()), Printer())
    session.wait_idle()  # model ready before the clock starts
    session.auto_split = autosplit.BY_KEY[auto_split]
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
    session.wait_idle()
    notes = [store.get(i) for i in dict.fromkeys(ids + started_ids)]
    notes = [n for n in notes if n]
    print(f"[done]  {samples.size / SAMPLE_RATE:.1f} s of audio in {time.monotonic() - started:.1f} s", file=sys.stderr)
    print(json.dumps(notes if len(notes) > 1 else notes[0], ensure_ascii=False, indent=2))
    return 0 if all(n and n.get("revisions") for n in notes) else 1


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(prog="voicepad", description="On-device voice notes.")
    parser.add_argument("--feed", metavar="WAV", help="transcribe a 16 kHz WAV through the live pipeline, no UI")
    parser.add_argument("--model", default=None, choices=list(models.BY_KEY), help="speech model for --feed")
    parser.add_argument("--split-at", type=float, action="append", default=[], metavar="SECONDS",
                        help="with --feed: press Split at this point in the file (repeatable)")
    parser.add_argument("--auto-split", default="OFF", choices=list(autosplit.BY_KEY),
                        help="with --feed: auto-split rule (default OFF)")
    parser.add_argument("--version", action="version", version=f"VoicePad {VERSION}")
    args, rest = parser.parse_known_args(argv)
    if args.feed:
        from .settings import Settings
        return feed(args.feed, args.model or Settings().engine.key, args.split_at, args.auto_split)
    from .window import run
    return run([sys.argv[0], *rest])


if __name__ == "__main__":
    sys.exit(main())
