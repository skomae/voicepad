# VoicePad's terminal app

`voicepad --tui` is the desktop app's flow in a TTY — listen, live preview,
split, notes — over the same pipeline as Android and the GTK window:

    voicepad --tui

    ┌ VoicePad ──────────────────────────────────────────────── 12:58 ┐
    │ Today                         │  ● Listening 0:06  ⣿⣿⣿⣤  ⧉   │
    │ ●   Just now  God, as a di…   │  → 3s  Parakeet v3              │
    │  2 min ago  After early ni…   │  ── Today ────────────────      │
    │ 48 min ago  Speaker 1: Aft…   │  09:12  After early nightfall…  │
    │                               │  12:57  Speaker 1: After early… │
    │                               │  ▸ 12:58  God, as a direct      │
    │                               │           consequence of the…   │
    │                               │           had given her a…      │
    └ space Listen n Split c Copy p Pin … ─────────────────────────────┘

The main pane is the same feed as the GNOME window, not a form: day dividers,
pinned notes first, then every note with its clock, oldest at the top and the
live one streaming in place at the bottom. It stays at the bottom like a chat;
scroll up to read back and it stops following. `enter` opens the highlighted
note on its own; `escape` goes back to the feed.

The meter is braille: the level right now, as a bar of full cells with a
partial one at the edge, so loudness reads at a glance without a moving trace.
When an auto-split rule is armed, `→ 3s` counts down beside it: the remaining
pause for a silence rule, the remaining interval for an every-N-minutes rule.

## What the screen says

An empty note reads `(transcribing…)` while it is still queued for its
transcription (`PENDING` or `IN_PROGRESS`); `(no speech)` is reserved for a
finished note (`DONE` or `FAILED`) that genuinely heard nothing, and
`(listening…)` for the live note. A note still on `(transcribing…)` under
load was never lost — it fills in on its own.

While listening, two warnings can join the status line, one short line each,
and neither one changes the state:

- `input very quiet — check input device / other apps using the mic` — the
  mean input level stayed below -45 dBFS for five seconds. Another app holding
  the microphone looks exactly like this; recording carries on regardless.
- `dropped N utterances (model behind)` — the transcription queue was full and
  whole utterances were discarded (`dropped 1 utterance (model behind)` for
  one). The count is cumulative for the run. In the terminal app it stays
  visible after you stop; in the GTK window it lives in the recording label
  and disappears when recording stops. A dropped utterance is gone, not
  merely late.

## Install

macOS and Linux, from the tap (the only Python it needs comes from Homebrew):

```bash
brew install skomae/voicepad/voicepad
voicepad                           # the terminal app is the default without a window
```

Without the Flatpak, from a checkout — any Python 3.10+:

```bash
uv tool install './linux[tui]'     # or: pipx install './linux[tui]'
```

The Flatpak ships it too: `flatpak run cc.x0t.VoicePad --tui`.

## Keys

| key | |
|---|---|
| `space` | start / stop listening |
| `n` | split: end this note, start the next without stopping |
| `c` | copy the selected note (system clipboard); while listening in the conversation view it copies the note that finished |
| `A` | auto-copy finished notes on / off (the top bar says which) |
| `V` | paste each finished note into the focused app |
| `T` | how long a pause has to be before a new note starts (any number of seconds) |
| `E` | edit the shown note in `$EDITOR`, then offer the new words for the dictionary (only when the dictionary is on) |
| `p` | pin / unpin the selected note |
| `s` | separate speakers from the next note |
| `S` | settings: the final pass, the prefilter, and the model download |
| `enter` | open the highlighted note (detail view) |
| `escape` | close the search, or go back to the feed |
| `/` | search notes; `escape` closes the search |
| `↑` `↓` | browse notes (the live note stops following until you start another) |
| `q` | quit (the last note's text is finished before the app exits) |

Enter opens a note; `c` copies it, like clicking a note in the GTK app.

Copying goes through the real clipboard, not a terminal escape: `pbcopy` on
macOS; `wl-copy` on Wayland (bundled in the Flatpak, so the sandbox talks to
the compositor directly); `xclip` / `xsel` on X11. OSC 52 is only the last
resort, and it is the terminal's call: kitty allows writes unless
`clipboard_control` says otherwise, and inside tmux it needs `allow-passthrough
on` (or the multiplexer's own `set-clipboard on`). A note that is still
recording copies its partial text. If none of them work you get a warning and
the app keeps running; `VOICEPAD_CLIPBOARD` forces one backend (`pbcopy`,
`wl-copy`, `xclip`, `xsel`, `osc52`, `none`).

Copying also shows a small toast with the beginning of the text, so there is no
doubt which note went to the clipboard. It is the one toast the terminal app
uses; everything else goes to the status strip.

Auto-copy follows the desktop app's "copy when done" setting: `A` toggles it,
and every finished note goes to the clipboard as soon as its text is ready.
Those copies raise the same toast as one you asked for — a note that lands in
the clipboard with no sign of it looks like nothing happened. The top bar always
shows both delivery settings — `auto-copy on · paste into app on` and every
combination of the two — so neither is a state you have to remember to check.

Pasting into the app (`V`) puts the words where you are looking instead of on
the clipboard: click into the app you are dictating into, the microphone keeps
recording, and each finished note is typed there. It is the same `pasteWhenDone`
setting the window's paste toggle uses. macOS sends the keys through System
Events and needs Accessibility for the terminal (System Settings > Privacy &
Security); X11 uses `xdotool type`; a Wayland session refuses synthetic keys
from other apps, so there the desktop app's portal toggle is the way and `c`
is the fallback. `VOICEPAD_TYPE` forces `macos`, `quartz`, `xdotool` or `none`.
If the terminal still has focus nothing is typed — those keys would land in the
app itself, where `q` quits — and the strip says to click into the window. Notes
recovered at startup are never typed.

`T` asks how long a pause has to be before a new note starts. Any whole number
of seconds, 1 to 3600, not just the presets; it is remembered in
`settings.json`. A typo says so and leaves the current rule alone.

While listening, that pause is a bar in the status line: `█████░░░░░` filling as
the silence accumulates, empty when you start speaking, full when the note is
about to split. It is blocks rather than the braille of the level meter beside
it, so the two never read as one bar, and the last moments turn red — the split
is coming without anyone having to read a number. The seconds stay next to it
for anyone who wants the exact figure.

The screen border is the live indicator: black around the window when it is
idle, red while it is listening — no word "record" on screen.

`E` opens the shown note in `$EDITOR` (then `$VISUAL`, then `vi`) and saves what
comes back as a revision marked `EDIT`; an editor that exits non-zero counts as a
cancel and changes nothing. Pressed on the live note once its words have arrived,
it behaves like `n` first: the note ends, the dictation carries on into the next
one, and the finished text is what the editor opens. When auto-copy is on, the
edited text goes to the clipboard as the editor closes, and the transcript that
was still on its way does not overwrite your correction.

The dictionary is **off by default**: a `dictionary.txt` neither changes a
transcript nor offers anything after an edit, and `Edit dictionary` is hidden
from the command palette, until you opt in with `"dictionaryEnabled": true` in
`settings.json`. With it on, an edit that brought in words the dictionary does
not already know lists them and `y` adds them to `dictionary.txt` — the same
offer the phone app makes after an edit, down to the details: case matters
("iphone" → "iPhone" is a new word), plain numbers do not count, a possessive
offers its word, and words the dictionary already has are left out. An added
word is a bare-word rule, so it fixes the casing of that word from the next
note on; a phrase still needs a `spoken => canonical` rule of its own.

## Audio

The text is the note; the voice is not kept. A note's audio is held in memory
as float samples while it is recorded and dropped when it finishes: nothing is
ever written under `recordings/`, so there is nothing to play back and nothing
on disk to leak. A crash loses the recording being made; only a note from an
older version (or an import) still has a file on disk.

Before voice detection the input is normalised to a consistent level: quiet
input is boosted up to 30×, and silence is not boosted, so a quiet microphone
still reaches the detector. Each committed utterance keeps a 1 s pre-roll, so a
short word right before the pause that committed it survives.

That prefilter can be turned off (`S`, then `r`): the raw audio goes straight to
the VAD and the model, the 0.3.3 behaviour. The Silero gate is coupled to it on
purpose — 0.65 while normalising (it exists only so the boost of room noise
between utterances does not merge them) and the original 0.5 on raw audio. The
toggle applies from the next note and persists as `audioPrefilter` in
`settings.json`; the level meter and the quiet-input hint read the raw input in
both modes. The GTK window has no switch for it (the flag works there too via
`settings.json`).

## Final pass

`S` opens the settings. `f` turns the final pass on, `r` toggles the prefilter,
and `d` downloads the final pass model
(Qwen3-ASR 0.6B, ~937 MB — the only place a download is ever started). With it
on, each finished note is transcribed again on its own thread; when the new
text is a plausible correction (not empty, not less than half the live words,
not more than twice them plus two) it is appended as a `FINAL_PASS` revision
and the status line says *Polished*. The live text is never replaced, and a note
you edited or deleted meanwhile is left alone. While you are still recording,
the polish of a finished note is deferred until you stop, so it never competes
with the live transcription; the samples stay in memory until then.

## Microphone

Chosen at startup, first that works:

1. **GStreamer** (`gi`) — the Flatpak, or Linux with PyGObject;
2. **`parec`** — any Linux desktop with PipeWire/PulseAudio, no packages needed;
3. **`sounddevice`** — macOS (CoreAudio via PortAudio, resampled to 16 kHz here).

`--feed FILE.wav` plays a 16 kHz WAV into the app instead of the microphone (the
same dev aid as the desktop app), and is what the headless tests use.

## Same data

`notes.json`, `recordings/`, `settings.json` and the models are the ones the
desktop app uses: `~/.var/app/cc.x0t.VoicePad/data/voicepad` in the Flatpak,
`~/.local/share/voicepad` on a plain Linux install. A note recorded in the TUI
opens in the window and vice versa; speaker labels, revisions and pinning are
the same fields.

On macOS that folder is `~/Library/Application Support/voicepad-cli`, *not*
`~/Library/Application Support/VoicePad`: the Mac app owns the latter and
writes a different `notes.json` (ISO dates, `Recordings/`), and the two paths
are one directory on a case-insensitive disk. `XDG_DATA_HOME` or `VOICEPAD_DATA`
moves all of it.

## Tests

```bash
# in a venv with the tui extra, against a data dir that has models/ (see below)
XDG_DATA_HOME=<fixture> python linux/tests/tui_smoke.py
```

Textual drives itself: keys are pressed, a WAV replaces the microphone, and the
assertions read `notes.json` and the widget tree — no terminal or person needed.
It covers a fed WAV, the notes list and day dividers, pinning, splitting into
two notes, pin/search UI, and that one voice stays unlabelled.

The fixture needs `voicepad/models` — symlink the models you already have:

```bash
mkdir -p "$FIX/voicepad" && ln -s ~/.var/app/cc.x0t.VoicePad/data/voicepad/models "$FIX/voicepad/models"
XDG_DATA_HOME="$FIX" python linux/tests/tui_smoke.py
```
