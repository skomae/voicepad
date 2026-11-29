"""Where VoicePad keeps its files.

Inside the Flatpak, XDG_DATA_HOME is ~/.var/app/cc.x0t.VoicePad/data, so
everything stays in the app's own folder and goes away with
`flatpak uninstall --delete-data`.
"""

import os
from pathlib import Path


def data_dir() -> Path:
    base = os.environ.get("XDG_DATA_HOME") or os.path.expanduser("~/.local/share")
    path = Path(base) / "voicepad"
    path.mkdir(parents=True, exist_ok=True)
    return path


def models_dir() -> Path:
    path = data_dir() / "models"
    path.mkdir(parents=True, exist_ok=True)
    return path


def recordings_dir() -> Path:
    path = data_dir() / "recordings"
    path.mkdir(parents=True, exist_ok=True)
    return path


VAD_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"


def bundled_vad() -> Path | None:
    """The Silero VAD shipped in the Flatpak (or pointed at for a dev run)."""
    candidates = [
        os.environ.get("VOICEPAD_VAD"),
        "/app/share/voicepad/silero_vad.onnx",
        str(Path(__file__).resolve().parents[2] / "android/app/src/main/assets/silero_vad.onnx"),
        str(models_dir() / "silero_vad.onnx"),
    ]
    for c in candidates:
        if c and Path(c).is_file():
            return Path(c)
    return None
