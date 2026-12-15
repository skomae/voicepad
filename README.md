# voicepad

On-device voice notes: recording starts the moment the app opens, speech is
transcribed locally into live bubbles, silence is trimmed and pauses split
utterances.

- [`android/`](android/README.md) — the Android app (sherpa-onnx: Parakeet,
  SenseVoice, Whisper; live translation; conversation mode).
- [`linux/`](linux/README.md) — native GTK 4 / libadwaita desktop app, shipped
  as a Flatpak for Fedora Atomic (Silverblue, Bluefin…) and any other distro;
  same sherpa-onnx models as Android (Parakeet, SenseVoice, Whisper).
- [`web/`](web/README.md) — browser/PWA demo of the same flow with the smallest
  English model (Whisper tiny.en, ~41 MB), installable and offline-capable:
  <https://voicepad.fr1.x0t.cc>.
- [`docs/wasm-plan.md`](docs/wasm-plan.md) — how the web version maps onto the
  Android architecture, and what is still open.
- [`docs/macos-cli.md`](docs/macos-cli.md) — the headless command line on a
  Homebrew Python (file in, text out; no window or microphone on macOS).
- [`docs/tui.md`](docs/tui.md) — `voicepad --tui`: the same pipeline in a
  terminal (record, live preview, notes, split, search).
- [`MANIFESTO.md`](MANIFESTO.md) — what VoicePad is for, the ten commitments it
  is held to, and the current priorities.

Big files are never committed: the build fetches its model artifacts once into
the gitignored `models/` cache at the repo root, and `scripts/models.sh` saves a
phone's speech models there too, so a clean build or a reinstall doesn't
re-download gigabytes. [`android/README.md#keeping-the-models`](android/README.md#keeping-the-models)
has the paths and the commands.
