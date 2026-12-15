# VoicePad on macOS

The whole pipeline runs natively on macOS: sherpa-onnx on the CPU, the same
models, VAD, splitting and speaker labelling as Linux and Android. The terminal
app records from the microphone; there is no GTK window, so `voicepad` with no
arguments opens the terminal app instead.

## Install

Homebrew, the supported way — it installs Python, the two binary wheels
(`sherpa-onnx`, `numpy`) and the Silero VAD, and keeps the app out of your
site-packages:

```bash
brew install skomae/voicepad/voicepad
voicepad                    # the terminal app: listen, live preview, notes
```

The formula is generated, not hand-written — `packaging/homebrew/gen-formula.py`
in the repo resolves the dependency set for macOS arm64/x86_64 and Linux
aarch64/x86_64 and pins every wheel sha256. Nothing needs Xcode, GStreamer, GTK
or a system Python.

From a checkout instead, if you want the working tree:

```bash
brew install uv
uv tool install './linux[tui]'      # provides `voicepad`; textual + sounddevice
```

Any of these install the `voicepad` command; `voicepad --version` confirms it.

## Use

```bash
voicepad                            # the terminal app (space to listen)
voicepad --feed memo.wav            # any 16 kHz mono WAV, no microphone
voicepad --feed interview.wav --split-at 30 --speakers
voicepad --feed meeting.wav --auto-split-seconds 7
```

`--feed` prints the note as JSON on stdout and sends progress and the running
text to stderr; 9.5 s of speech transcribed in ~0.3 s on an M-series CPU. The
terminal app keeps the text and deletes the audio once it has been transcribed.

Make a WAV from anything macOS can play, at the rate VoicePad expects:

```bash
afconvert -f WAVE -d LEI16@16000 -c 1 memo.m4a memo.wav
```

`--model` accepts the same keys as Linux: `PARAKEET_V3` (default),
`AUTO_ASIAN`, `PARAKEET_V2`, `SENSE_VOICE`, `WHISPER_TINY_EN`,
`WHISPER_BASE_EN`, `WHISPER_SMALL_EN`, `WHISPER_SMALL`, `WHISPER_TURBO`.

## Microphone

CoreAudio through PortAudio, resampled to 16 kHz here, because most Mac inputs
only offer 44.1 or 48 kHz. macOS asks once per app: the first time you press
`space`, approve the microphone for whatever launches `voicepad` (Terminal,
iTerm, kitty…). `voicepad --feed FILE.wav` skips the microphone entirely.

Input is normalised to a consistent level before voice detection — quiet input
is boosted up to 30×, silence is not — and each committed utterance keeps a 1 s
pre-roll, so a short leading word survives. Turn that prefilter off with
`"audioPrefilter": false` in `settings.json` (or `S`, then `r` in the terminal
app's settings): raw audio then goes straight to the VAD and the model with the
original 0.5 speech threshold (0.65 exists only to compensate for the
normalizer's boost of room noise). The level meter and the quiet-input hint
still read the raw input either way. The GTK window has no switch for it; the
`settings.json` flag applies there too. While listening, a very quiet input
for five seconds shows `input very quiet — check input device / other apps
using the mic` in the status line: a warning only, usually another app holding
the microphone. If the model falls behind and whole utterances are dropped, the
status line counts them: `dropped N utterances (model behind)`. An empty note
reads `(transcribing…)` until its transcription lands; only a finished note
that heard nothing reads `(no speech)`. The final pass waits while you are
still recording, so polishing finished notes never competes with the live
transcription.

## Where things live

`~/Library/Application Support/voicepad-cli/` — `notes.json`, `recordings/`,
`models/`, `settings.json`. Set `XDG_DATA_HOME` or `VOICEPAD_DATA` to put them
somewhere else.

Deliberately **not** `~/Library/Application Support/VoicePad`, which is the Mac
app's folder — the two are the same directory on a case-insensitive disk, and
the app writes a different `notes.json` (ISO dates, `Recordings/`). The
terminal app reads a file in either schema if you point it at one, but the two
never share a file.

Models download from GitHub Releases on first use: Whisper tiny ~120 MB,
Parakeet v3 ~490 MB, the CAM++ voice model ~28 MB. The Silero VAD (~2 MB) ships
inside the Homebrew install, so it is never downloaded.

## Dictionary

Off by default: a `dictionary.txt` on disk does nothing until you opt in with
`"dictionaryEnabled": true` in `settings.json`. With it on, a `dictionary.txt`
next to the notes fixes spellings after the fact — one rule per
line, `#` for comments:

```
voice pad => VoicePad     replace what was heard with the spelling you want
VoicePad                  fix the casing of a word that is already right
```

Rules apply in order, ignoring case, on word boundaries, so a rule for `App`
leaves `Apple` alone, and applying them twice changes nothing. Editing the file
takes effect on the next note; no restart.

The terminal app fills it in for you when it is on: edit a note with `e` and
the words the edit introduced are offered for saving, exactly as the phone app
offers them after an edit.

This is a text pass rather than hotword biasing on purpose: sherpa-onnx can
bias a transducer with hotwords, but only when the model ships a BPE vocabulary
to encode them into, and none of the downloadable archives do. Parakeet's
`tokens.txt` rejects every word, and the zipformer exports skip hotwords
outright. A dictionary costs nothing and works the same for every engine.

## Language

The language to listen for defaults to English. `settings.json` keeps it under
`language`; `--language CODE` overrides it for one run (`en`, `zh`, `ja`, `ko`,
`yue`, or empty to let the model decide). Whisper and SenseVoice are told it;
Parakeet has no language parameter and ignores it, and *Auto: Asian + English*
still detects the language per utterance so its routing keeps working.

## Blocked networks

A corporate proxy can block the release host while `github.com` itself works,
which stops the models arriving. `VOICEPAD_MODEL_BASE` points every download at
a mirror instead — an http folder, or a `file://` directory holding the same
archives:

```bash
# a copy on a USB stick, or a folder synced from another machine
VOICEPAD_MODEL_BASE=file:///Users/you/models voicepad --feed memo.wav

# an http server on your LAN or tailnet
VOICEPAD_MODEL_BASE=http://tower:8000/models voicepad
```

The file names are unchanged (`<archive>.tar.bz2`, `silero_vad.onnx`,
`3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx`), so a mirror is
just a folder with those files in it. Put the variable in your shell profile to
make it permanent.

A TLS-intercepting proxy is the other way this fails: Python's OpenSSL refuses a
CA certificate whose `basicConstraints` is not marked critical — common on
corporate proxies — while `curl` accepts it, so the download dies in Python and
would succeed in curl. VoicePad notices the certificate error and retries the
same URL through `curl` automatically, so those downloads work untouched. The
mirror variable is still the better answer when you can use it: it avoids the
network entirely, and a `curl` fallback has no way to report progress on a
487 MB archive.

Copying a model in by hand works too, with no variable at all: the models are
plain folders under `models/<archive>/`, and an installed one is marked by a
`.complete` file. `scp -r` a folder from a machine that already has it into
`~/Library/Application Support/voicepad-cli/models/` and VoicePad uses it as-is
(`--model WHISPER_TINY_EN` for the 120 MB one).

## Limits

- No GTK window, no translation, no conversation mode, no on-device LLM — those
  stay on Android and in the Mac app.
- Opus audio needs GStreamer; WAV notes do not.
- The Apple Silicon build is CPU-only (`onnxruntime` CPU provider); no CoreML
  or Metal acceleration.
- Speaker separation needs two *well-recorded* voices; synthetic voices defeat
  it.

## Uninstall

```bash
brew uninstall voicepad                             # or: uv tool uninstall voicepad-cli
rm -rf "$HOME/Library/Application Support/voicepad-cli"   # models, notes
```
