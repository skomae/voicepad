"""The speech models (EngineChoice.kt) and their download (ModelManager.kt)."""

import os
import shutil
import tarfile
import threading
import urllib.request
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

from . import paths

TRANSDUCER, WHISPER, SENSE_VOICE, AUTO = "transducer", "whisper", "sense_voice", "auto"

#: Where the archives come from. A corporate network can block the release host
#: while github.com itself works, so VOICEPAD_MODEL_BASE points the download at a
#: mirror: an http(s) folder, or a file:// URL for a copy on the local disk. The
#: file name inside it is the archive name, unchanged.
DEFAULT_BASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models"


def download_base() -> str:
    base = os.environ.get("VOICEPAD_MODEL_BASE", "").strip()
    return base.rstrip("/") if base else DEFAULT_BASE


def mirrored(url: str) -> str:
    """The same file from the mirror, by name. The speaker model and the VAD live
    under different release folders than the archives, so a mirror serves all of
    them flat: `<base>/<file name>`."""
    base = os.environ.get("VOICEPAD_MODEL_BASE", "").strip().rstrip("/")
    return f"{base}/{url.rsplit('/', 1)[-1]}" if base else url


@dataclass(frozen=True)
class EngineChoice:
    key: str
    archive: str
    display_name: str
    short_name: str
    size_mb: int
    kind: str
    languages: str

    @property
    def components(self) -> list["EngineChoice"]:
        return [PARAKEET_V3, SENSE_VOICE_MODEL] if self.kind == AUTO else [self]

    @property
    def download_url(self) -> str:
        return f"{download_base()}/{self.archive}.tar.bz2"


PARAKEET_V3 = EngineChoice(
    "PARAKEET_V3", "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8",
    "Auto: Western (Parakeet v3)", "Parakeet v3", 490, TRANSDUCER,
    "English, French, Spanish, German and 21 more European languages",
)
SENSE_VOICE_MODEL = EngineChoice(
    "SENSE_VOICE", "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17",
    "SenseVoice (Chinese & East Asian)", "SenseVoice", 165, SENSE_VOICE,
    "Mandarin, Cantonese, English, Japanese, Korean",
)
CHOICES = [
    PARAKEET_V3,
    EngineChoice("AUTO_ASIAN", "", "Auto: Asian + English (SenseVoice + Parakeet)", "Auto Asian", 655, AUTO,
                 "Mandarin, Cantonese, Japanese, Korean via SenseVoice; English via Parakeet"),
    EngineChoice("PARAKEET_V2", "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8",
                 "Parakeet TDT v2 (English)", "Parakeet v2", 480, TRANSDUCER, "English only"),
    SENSE_VOICE_MODEL,
    EngineChoice("WHISPER_TINY_EN", "sherpa-onnx-whisper-tiny.en",
                 "Whisper Tiny (English)", "Whisper tiny", 120, WHISPER, "English only"),
    EngineChoice("WHISPER_BASE_EN", "sherpa-onnx-whisper-base.en",
                 "Whisper Base (English)", "Whisper base", 210, WHISPER, "English only"),
    EngineChoice("WHISPER_SMALL_EN", "sherpa-onnx-whisper-small.en",
                 "Whisper Small (English)", "Whisper small", 640, WHISPER, "English only"),
    EngineChoice("WHISPER_SMALL", "sherpa-onnx-whisper-small",
                 "Whisper Small (multilingual)", "Whisper small ML", 640, WHISPER, "~100 languages"),
    EngineChoice("WHISPER_TURBO", "sherpa-onnx-whisper-turbo",
                 "Whisper Large v3 Turbo", "Whisper turbo", 560, WHISPER, "~100 languages (best, slowest)"),
]
BY_KEY = {c.key: c for c in CHOICES}
DEFAULT = PARAKEET_V3


def directory(choice: EngineChoice) -> Path:
    return paths.models_dir() / choice.archive


def is_installed(choice: EngineChoice) -> bool:
    return all((directory(c) / ".complete").exists() for c in choice.components)


def discard(choice: EngineChoice):
    """Deletes the model folders (e.g. after they failed to load) so they download fresh."""
    for c in choice.components:
        shutil.rmtree(directory(c), ignore_errors=True)


def install(choice: EngineChoice, progress: Callable[[float], None], cancel: threading.Event | None = None):
    """Downloads every archive `choice` needs; `progress` reports 0..1 across all of them."""
    parts = choice.components
    for i, part in enumerate(parts):
        _install_one(part, lambda p, i=i: progress((i + p) / len(parts)), cancel)
    progress(1.0)


def _wanted(name: str) -> bool:
    return name.endswith("tokens.txt") or name.endswith(".int8.onnx")


class _Counting:
    def __init__(self, raw, total: int, report: Callable[[float], None]):
        self.raw, self.total, self.report = raw, total, report
        self.count = self.last = 0

    def read(self, n=-1):
        data = self.raw.read(n)
        self.count += len(data)
        if self.total > 0 and self.count - self.last > 512 * 1024:
            self.last = self.count
            self.report(min(self.count / self.total, 0.999))
        return data


def _install_one(choice: EngineChoice, progress, cancel):
    """Streams the .tar.bz2 straight into the model folder, keeping only the
    int8 weights and token files."""
    if is_installed(choice):
        return
    target = directory(choice)
    shutil.rmtree(target, ignore_errors=True)
    target.mkdir(parents=True)
    req = urllib.request.Request(choice.download_url, headers={"User-Agent": "VoicePad-Linux"})
    with urllib.request.urlopen(req, timeout=60) as resp:
        # A file:// mirror has no headers, so progress has nothing to divide by.
        headers = getattr(resp, "headers", None)
        total = int(headers.get("Content-Length") or 0) if headers else 0
        counted = _Counting(resp, total, progress)
        with tarfile.open(fileobj=counted, mode="r|bz2") as tar:
            for entry in tar:
                if cancel is not None and cancel.is_set():
                    raise InterruptedError("Download cancelled")
                if not entry.isfile():
                    continue
                name = entry.name.rsplit("/", 1)[-1]
                if not _wanted(name):
                    continue
                src = tar.extractfile(entry)
                with open(target / name, "wb") as out:
                    shutil.copyfileobj(src, out, 1 << 16)
    (target / ".complete").write_text(choice.archive)
    progress(1.0)


def ensure_vad() -> Path:
    """The Silero VAD model, downloading it once if this isn't the Flatpak build."""
    found = paths.bundled_vad()
    if found:
        return found
    target = paths.models_dir() / "silero_vad.onnx"
    tmp = target.with_suffix(".part")
    urllib.request.urlretrieve(mirrored(paths.VAD_URL), tmp)
    tmp.rename(target)
    return target
