# VoicePad for Linux

A native GTK 4 / libadwaita desktop app that ships as a **Flatpak**, so it
installs on Fedora Atomic (Silverblue, Kinoite, Bluefin, Aurora, Bazzite)
without layering anything onto the OS image. It also runs on any other
distribution with Flatpak.

It uses the same speech stack as Android: [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)
running Parakeet, SenseVoice and Whisper on the CPU. The web demo's Whisper
tiny is not used here.

```bash
cd linux
./build.sh                    # build, install for this user, write build/voicepad.flatpak
flatpak run cc.x0t.VoicePad   # or open VoicePad from the app grid
```

To install on another machine, copy `build/voicepad.flatpak` over and run
`flatpak install --user voicepad.flatpak`. The GNOME 51 runtime comes from
Flathub automatically.

## What it does

- **Recording starts when the window opens.** You can turn that off in the menu
  under *Record when opened*. A red frame, `● REC 0:12` in the title and a
  Winamp-style braille spectrum show that it is recording: each column is a
  frequency band, its dots are that band's level in dB, green through amber to
  red, with peak dots that fall back — so you can see the mic is picking you up
  and what the voice sounds like.
- **Silence trimming and pause splitting** use the Android app's Silero VAD
  file and its settings: a 0.25 s pause ends an utterance, anything shorter
  than 0.25 s is dropped, and speech running past 20 s is cut. Input is
  normalised to a consistent level before detection — quiet input is boosted
  up to 30×, silence is not — and each committed utterance keeps a 1 s
  pre-roll, so a short leading word survives. `"audioPrefilter": false` in
  `settings.json` (or `S`, then `r` in the terminal app) turns that off and
  feeds raw audio straight to the VAD and the model, with the original 0.5 VAD
  threshold instead of 0.65. Each utterance is transcribed as
  soon as its pause is detected.
- **Live preview.** Every 1.2 s the sentence in progress is transcribed again
  and shown in italics, as the Android app does.
- **Split** (scissors, or Ctrl+Enter) ends the current note at that moment and
  starts a new one without stopping the microphone.
- **Auto-split** (the badge next to the scissors, e.g. `5s`): start a new
  note after 2, 3, 5 (default), 10 or 30 s of silence, every 5, 15 or 30
  minutes, or **any number of seconds** you pick under *Any number of
  seconds…* (1 to 3600). The timed rules split at the first pause after the
  interval, or a minute later regardless. A note with nothing said in it is
  never split off. These are the Android app's rules.
- **Models** (the button at the top left): *Auto: Western* (Parakeet v3, the
  default), *Auto: Asian + English* (SenseVoice → Parakeet), Parakeet v2,
  SenseVoice, and Whisper tiny.en, base.en, small.en, small and large-v3
  turbo. Each is the same archive the Android app downloads from GitHub
  Releases, fetched once. Only the `*.int8.onnx` and `tokens.txt` files are
  kept. A network that blocks the release host can point the download at a
  mirror with `VOICEPAD_MODEL_BASE` — see
  [`../docs/macos-cli.md`](../docs/macos-cli.md#blocked-networks).
- **Paste when done** (the clipboard button in the toolbar): each note
  finished from a live recording is typed into the app you're using. With
  auto-split, that turns VoicePad into dictation for any app. The text is
  typed through GNOME's RemoteDesktop portal, because a Wayland app can't send
  keys to other windows and GNOME only lets the focused app set the
  clipboard. GNOME asks once; the grant is remembered
  (`flatpak permission-reset cc.x0t.VoicePad` revokes it). Notes aren't typed into VoicePad's own
  window, and notes recovered at startup aren't typed at all.
- **Separate speakers** (the two-people button in the toolbar, also in the
  menu; off by default): tell voices apart in new notes. Each utterance gets
  a voice fingerprint from the same CAM++ model the Android app uses (28 MB,
  downloaded once), and a note with a second voice in it is written as
  paragraphs labelled "Speaker 1:", "Speaker 2:"… A note with one voice reads
  exactly as before. The button is accent-coloured while it's on. The setting
  applies from the next note; turning it off releases the model. In practice
  it tells two well-recorded voices apart (measured 0.14 similarity between
  different speakers, 0.92 within one); synthetic voices and heavy background
  noise defeat it.
- **Final pass** (menu → Preferences, off by default): each finished note is
  transcribed again with Qwen3-ASR 0.6B on its own thread. The better text is
  added as a `FINAL_PASS` revision and the live text is never replaced, so a
  note the model misreads — or one you corrected by hand — keeps what it had.
  A note's footer reads *polishing…* while it works and the model's name
  (`Qwen3-ASR 0.6B`) once it has, because every revision says what produced
  it. The model is a 937 MB download, fetched once, and only Preferences ever
  starts one: switching the feature on with no model fetches it with progress
  in a banner, and until it arrives each note simply keeps its live text. A
  note never downloads anything. Audio never reaches the disk, so the polish
  runs once the note is done, while its samples still exist; while you are
  still recording it waits until you stop, so it never competes with the live
  transcription.
- **Status you can read**: a note still waiting for its transcription reads
  *(transcribing…)*; only a finished note that heard nothing reads *No speech
  detected*. While recording, a very quiet input shows `input very quiet —
  check input device / other apps using the mic` (a warning only, the
  recording carries on), and whole utterances lost when the model falls behind
  are counted: `dropped N utterances (model behind)`.
- **Notes**: click a note to copy it. Each note shows how long ago it was
  recorded ("2 min ago", "3 h ago"), with the exact time in its tooltip, and
  the list is divided by day — *Today*, *Yesterday*, then e.g. *Wednesday 26
  November* — with pinned notes under *Pinned* at the top. Each note has
  buttons to edit, pin
  (pinned notes stay at the top) and play. The ⋮ menu has *Restore the
  transcribed text* after an edit, and delete. Search with Ctrl+F. An edit is
  saved as a new revision, so the transcribed text is kept. **Copy when done** is on by default and puts each
  finished note on the clipboard.
- **Automatic clean-up** (menu → Preferences), from the Android app: delete
  "No speech detected" notes, delete recorded files while keeping the text, or
  compress a recording to Opus (~a tenth of the size; it still plays). Each one
  acts after a delay you choose: Off, immediately,
  3, 15 or 30 minutes, 1 h, 3 h, 24 h, 7 or 30 days. By default empty notes
  are deleted immediately, recorded files after 1 hour, and nothing is
  compressed. It runs at launch and every minute while the app is open. Notes
  that are recording or transcribing are never touched, pinned notes keep
  their audio, and compression waits while you record. Only notes that still
  have a recording on disk — older notes and imports — are affected: a note
  recorded by this build keeps its audio in memory and never writes one.
- **Audio stays in memory**: a note's recording is held as float samples while
  the note is recorded and dropped when it finishes. Nothing is written under
  `recordings/`, so there is nothing to delete, compress or leak. Two things
  are given up for that: a crash loses the recording being made, and a model
  that falls behind drops the audio it could not read — the note keeps the
  partial text.
- **Crash-safe notes**: every change to the notes file is atomic, with a `.bak`
  copy, so the text survives a crash even though the audio does not.
- **Final pass** (off by default, `S` then `f` in the terminal app): Qwen3-ASR
  0.6B transcribes each finished note again on its own thread and appends a
  `FINAL_PASS` revision when the new text is a plausible correction — the live
  text is never replaced, and a note the model misread keeps what it had. The
  model is a 937 MB download, started only by the settings action (`S`, then
  `d`), never by a note.
- **Dictionary** (off by default): a `dictionary.txt` next to the notes holds
  `spoken => canonical` rules and bare-word casing fixes applied to every
  transcript, and `E` offers the new words an edit brought in. Both are off
  until you put `"dictionaryEnabled": true` in `settings.json`; with the flag
  off a dictionary file is ignored.
- **Prefilter** (on by default): set `"audioPrefilter": false` in
  `settings.json` (or `S`, then `r` in the terminal app) to feed raw audio
  straight to the VAD and the model instead of normalising it first; the VAD
  threshold follows (0.5 instead of 0.65). The window has no switch for it —
  the setting works there too.
- Closing the window stops recording and lets the last transcription
  finish before the app quits.

Performance on this machine: Parakeet v3 transcribed 19 s of speech in
0.8 s on 4 CPU threads.

## Where things live

Everything is inside the Flatpak's own folder,
`~/.var/app/cc.x0t.VoicePad/data/voicepad/`:

| | |
| --- | --- |
| `notes/YYYYMMDD.json` (+ `.bak`) | notes, using the Android `Note` field names |
| `recordings/*.wav`, `*.opus` | only for notes from an older version or an import; a note recorded now has no file |
| `models/<archive>/` | downloaded speech models (and `sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25/` for the final pass) |
| `settings.json` | model, auto-split (and its custom seconds), clean-up ages, *Copy when done*, *Paste when done* (and its portal restore token), *Record when opened*, *Separate speakers*, *Final pass*, *Prefilter* (`audioPrefilter`, on by default), *Dictionary* (`dictionaryEnabled`, off by default) |

`flatpak uninstall --delete-data cc.x0t.VoicePad` removes all of it.

## Sandbox permissions

| | why |
| --- | --- |
| `--socket=pulseaudio` | microphone and playback (PipeWire's PulseAudio server) |
| `--share=network` | the one-time model download from GitHub Releases |
| `--socket=wayland`, `--socket=fallback-x11`, `--device=dri`, `--share=ipc` | the window |

The app has no access to your files outside its own folder.

## Layout

```
cc.x0t.VoicePad.yml   Flatpak manifest (GNOME 51 runtime, Python 3.14 wheels pinned by sha256)
../packaging/homebrew/  gen-formula.py + Formula/voicepad.rb (the Homebrew tap for macOS and Linux)
pyproject.toml        the terminal app as an installable package (voicepad-cli; macOS, any distro)
build.sh              build + install + bundle
data/                 .desktop, AppStream metainfo, icon
voicepad/
  main.py             entry point; --feed for headless runs
  window.py           GTK 4 / libadwaita UI
  session.py          recording pipeline (RecordingController.kt core)
  detector.py         Silero VAD (SpeechDetector.kt)
  chunks.py           ChunkPlanner.kt
  engine.py           SherpaEngine.kt + AutoEngine.kt + the final pass (Qwen3-ASR)
  models.py           EngineChoice.kt + ModelManager.kt
  finalpass_ui.py     the window's final pass decisions (switch, download row, progress)
  speakers.py         SpeakerEmbedder.kt + SpeakerClustering.kt + SpeakerTranscript.kt
  text.py             joining utterance text (no space between Chinese/Japanese)
  dates.py            relative times on notes, absolute day dividers
  notes.py            Note/NoteStore schema, in-memory note audio, WAV reading for legacy notes
  audio.py            GStreamer microphone capture and playback
```

## CI

`.github/workflows/linux-flatpak.yml` builds the Flatpak in Flathub's GNOME 51
image, runs `tests/smoke.py` inside the installed build, and uploads
`voicepad.flatpak` as an artifact. It only runs for changes under `linux/`
(or to the workflow itself), so Android-only work doesn't trigger it.

## Testing without a microphone

`--feed` sends a 16 kHz mono WAV through the same path the microphone uses
(frames → VAD → commits → note) and prints the note as JSON:

```bash
flatpak run cc.x0t.VoicePad --feed ~/.var/app/cc.x0t.VoicePad/cache/speech.wav
```

Add `--auto-split-seconds 7` for any pause length, or `--speakers` to tell
voices apart.

The file has to be somewhere the sandbox can read, such as the app's own
cache folder.

## The terminal app

`voicepad --tui` (or `flatpak run cc.x0t.VoicePad --tui`) is the same pipeline
in a TTY: the notes feed with day dividers, the live preview, split, pin,
search and the speaker toggle. The Flatpak ships it, so nothing extra to
install. On macOS and Linux without the Flatpak:

```bash
brew install skomae/voicepad/voicepad     # macOS + Linux, from the tap
uv tool install './linux[tui]'            # or: pipx install './linux[tui]'
```

A Homebrew or pip install has no window, so plain `voicepad` opens this.

| key | |
|---|---|
| `space` | listen / stop |
| `n` | split into the next note |
| `c` `p` | copy / pin the selected note |
| `A` | auto-copy finished notes on / off (the same *Copy when done* setting as the window) |
| `V` | paste each finished note into the focused app (the same *Paste when done* setting) |
| `s` | separate speakers from the next note |
| `S` | settings: the final pass, the prefilter, and the model download |
| `enter` | open the highlighted note |
| `escape` | close the search / back to the feed |
| `/` | search (`escape` closes it) |
| `↑` `↓` | browse notes; the live note stops following |
| `q` | quit |

Microphone: GStreamer in the Flatpak, `parec` on a plain Linux install,
`sounddevice` on macOS. `--feed FILE.wav` drives it from a file instead. The
text is kept; the audio never leaves memory, so nothing is deleted after
transcription. An empty note reads `(transcribing…)` while it is still queued
for transcription — only a finished note with no words reads `(no speech)` —
and while listening a very quiet input or a model that fell behind says so in
the status line. See [`../docs/tui.md`](../docs/tui.md).

## The command line on macOS

The whole thing installs with Homebrew — the terminal app and the `--feed`
command, no Flatpak, GTK or GStreamer, only `sherpa-onnx` and `numpy` wheels
(Apple Silicon and Intel, Python 3.13):

```bash
brew install skomae/voicepad/voicepad
voicepad                    # the terminal app
voicepad --feed memo.wav --speakers
```

The formula is generated by `packaging/homebrew/gen-formula.py`, which pins
every wheel sha256 for macOS arm64/x86_64 and Linux aarch64/x86_64 and ships it
in the tap `skomae/homebrew-voicepad`. See
[`../docs/macos-cli.md`](../docs/macos-cli.md) for `afconvert`, the microphone
permission, and where macOS keeps the notes and models
(`~/Library/Application Support/voicepad-cli`, deliberately not the Mac app's
folder).

Five environment variables help with development:

- `VOICEPAD_DATA=DIR` keeps notes, models and settings in `DIR`; without it they
  live in `~/.local/share/voicepad` (or `XDG_DATA_HOME/voicepad`).
- `VOICEPAD_MODEL_BASE=URL` fetches the models from a mirror (an http folder or
  a `file://` directory) instead of GitHub Releases.
- `VOICEPAD_MIC_FILE=x.wav` plays a WAV in place of the microphone (fed as fast
  as the pipeline takes it, so the terminal app and `--feed` both use it).
- `VOICEPAD_QWEN3_DIR=DIR` points the final pass at an already-downloaded
  Qwen3-ASR folder instead of `models/sherpa-onnx-qwen3-asr-…`.
- `VOICEPAD_SCREENSHOT=a.png:5,b.png:12` saves the window at those seconds,
  then closes it.

For a run without building, use the runtime's Python with the wheels unpacked
somewhere on `PYTHONPATH`:

```bash
flatpak run --command=python3 --own-name=cc.x0t.VoicePad --socket=wayland --socket=pulseaudio \
  --device=dri --filesystem=$PWD --env=PYTHONPATH=/path/to/wheels:$PWD org.gnome.Platform//51 -m voicepad.main
```

## Not in the Linux version yet

Translation (ML Kit has no Linux equivalent), conversation mode,
background-voices mode, revision history UI, archive, the G1 glasses,
keyboard mode and the on-device LLM. The note schema leaves room for all of
them.

x86_64 only for now. aarch64 would need the matching wheels added to the
manifest.

## Building on a nearly full disk

OSTree, which Flatpak uses for storage, refuses to write when a disk has less
than 3% free. That is 30 GB on a 1 TB drive. `build.sh` creates its own build
repository with a fixed 1 GB floor, so the build still works.
