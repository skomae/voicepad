# VoicePad's command line on macOS (Homebrew Python)

The headless half of VoicePad runs natively on macOS: sherpa-onnx transcribes a
16 kHz WAV on the CPU, with the same models, VAD, splitting and speaker
labelling as the Linux app. There is **no window and no microphone capture** on
macOS — recording still lives in the Android app and the Linux Flatpak — so on a
Mac this is a file-in / text-out tool.

Nothing needs Xcode, GStreamer, GTK or a system Python. It is a pure-Python
package (`voicepad_cli-*.whl`, `py3-none-any`) plus two binary wheels:
`sherpa-onnx` and `numpy`, both published for `macosx_11_0_arm64` (Apple
Silicon) and `macosx_10_13+` Intel, for CPython 3.10–3.14.

## Install

```bash
brew install uv                     # or: brew install python@3.13 pipx
git clone https://github.com/skomae/voicepad
cd voicepad

# installs the `voicepad` command in ~/.local/bin
uv tool install ./linux

voicepad --version
```

To pin it to Homebrew's Python instead of uv's managed one (either works —
3.10 or newer):

```bash
uv tool install --python "$(brew --prefix)/bin/python3.13" ./linux
```

With pipx:

```bash
brew install pipx python@3.13
pipx install ./linux --python "$(brew --prefix python@3.13)/bin/python3.13"
```

## Use

```bash
# any 16 kHz mono WAV; 6.6 s of speech transcribed in ~0.3 s on an M-series CPU
voicepad --feed memo.wav

# pick a model (first use downloads it once), split, or label two voices
voicepad --feed memo.wav --model WHISPER_TINY_EN
voicepad --feed interview.wav --split-at 30 --speakers
voicepad --feed meeting.wav --auto-split-seconds 7
```

The note is printed as JSON on stdout; progress and the running text go to
stderr. Files are copied into `~/Library/Application Support/voicepad/`
(`notes.json`, `recordings/`, `models/`); set `XDG_DATA_HOME` to put them
somewhere else. Models download from GitHub Releases on first use: Whisper tiny
~120 MB, Parakeet v3 ~490 MB, the CAM++ voice model ~28 MB, Silero VAD ~2 MB.

Make a WAV from anything macOS can play, at the rate VoicePad expects:

```bash
afconvert -f WAVE -d LEI16@16000 -c 1 memo.m4a memo.wav
```

`--model` accepts the same keys as Linux: `PARAKEET_V3` (default),
`AUTO_ASIAN`, `PARAKEET_V2`, `SENSE_VOICE`, `WHISPER_TINY_EN`,
`WHISPER_BASE_EN`, `WHISPER_SMALL_EN`, `WHISPER_SMALL`, `WHISPER_TURBO`.

## Limits

- **WAV in, text out.** No microphone, no live preview, no window. Running
  `voicepad` with no `--feed` prints where the window lives (Linux) and exits 2.
- **Opus audio needs GStreamer**, which WAV notes do not. Transcribing a
  compressed note (`.opus`) only matters for the Linux app's archive; if you
  want it, `brew install gstreamer pygobject3` and make sure the GStreamer
  typelib is on `GI_TYPELIB_PATH`. Everything else works without it.
- The Apple Silicon build is CPU-only (`onnxruntime` CPU provider); no CoreML
  or Metal acceleration is wired up.
- Speaker separation needs two *well-recorded* voices (it is the same CAM++
  model the Android app uses); synthetic voices defeat it.

## Uninstall

```bash
uv tool uninstall voicepad-cli      # or: pipx uninstall voicepad-cli
rm -rf "$HOME/Library/Application Support/voicepad"   # models, notes, audio
```
