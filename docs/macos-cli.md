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
