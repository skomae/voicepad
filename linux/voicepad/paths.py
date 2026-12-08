"""Where VoicePad keeps its files.

Inside the Flatpak, XDG_DATA_HOME is ~/.var/app/cc.x0t.VoicePad/data, so
everything stays in the app's own folder and goes away with
`flatpak uninstall --delete-data`. XDG_DATA_HOME always wins where it is set
(the tests rely on it); otherwise Linux uses ~/.local/share/voicepad.

On macOS the terminal app keeps ~/Library/Application Support/voicepad-cli:
the Mac app already owns ~/Library/Application Support/VoicePad — the same
folder on a case-insensitive disk — and writes a different notes.json (ISO
dates, Recordings/), so sharing it would mix two schemas in one file.
VOICEPAD_DATA points any of them somewhere else.
"""

import os
import sys
from pathlib import Path


def _ensure(path: Path) -> Path:
    """mkdir -p that tolerates the directory appearing at the same moment.

    Two voicepad processes starting together both create these, and
    `mkdir(parents=True, exist_ok=True)` can still raise FileExistsError for an
    intermediate directory; a symlink to a models dir is a normal setup."""
    try:
        path.mkdir(parents=True, exist_ok=True)
    except FileExistsError:
        if not path.is_dir():
            raise
    return path


def data_dir() -> Path:
    if os.environ.get("VOICEPAD_DATA"):
        path = Path(os.environ["VOICEPAD_DATA"]).expanduser()
    elif os.environ.get("XDG_DATA_HOME"):
        path = Path(os.environ["XDG_DATA_HOME"]) / "voicepad"
    elif sys.platform == "darwin":
        path = Path.home() / "Library" / "Application Support" / "voicepad-cli"
    else:
        path = Path.home() / ".local" / "share" / "voicepad"
    return _ensure(path)


def models_dir() -> Path:
    return _ensure(data_dir() / "models")


def recordings_dir() -> Path:
    return _ensure(data_dir() / "recordings")


VAD_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"


def bundled_vad() -> Path | None:
    """The Silero VAD shipped with the app: the Flatpak, a Homebrew install
    (libexec/share/voicepad, i.e. the venv's prefix), or pointed at for a dev run."""
    candidates = [
        os.environ.get("VOICEPAD_VAD"),
        "/app/share/voicepad/silero_vad.onnx",
        str(Path(sys.prefix) / "share" / "voicepad" / "silero_vad.onnx"),
        str(Path(__file__).resolve().parents[2] / "android/app/src/main/assets/silero_vad.onnx"),
        str(models_dir() / "silero_vad.onnx"),
    ]
    for c in candidates:
        if c and Path(c).is_file():
            return Path(c)
    return None
