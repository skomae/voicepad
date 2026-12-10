"""Where the terminal app's audio comes from.

One interface, four sources:

- GStreamer (`audio.Microphone`) — the Flatpak and any Linux box with PyGObject;
- `parec` on Linux — PipeWire/PulseAudio in a plain venv, no system packages;
- `sounddevice` on macOS — PortAudio ships inside its wheel, capture is resampled
  to 16 kHz here because most Mac inputs only offer 44.1/48 kHz;
- a WAV file — `--feed`, and the headless tests, with no microphone at all.

Everything emits 16 kHz mono float32 frames in ~50 ms blocks, the same contract
as the microphone pipeline in `audio.py`.
"""

import os
import shutil
import subprocess
import threading
import time
from pathlib import Path
from typing import Callable

import numpy as np

from . import SAMPLE_RATE

BLOCK = SAMPLE_RATE // 20          # 50 ms
Frames = Callable[[np.ndarray], None]
Error = Callable[[str], None]


class Source:
    """A running (or startable) source of 16 kHz frames."""

    def start(self): ...
    def stop(self): ...
    @property
    def running(self) -> bool: return False


class FileSource(Source):
    """Feeds a 16 kHz WAV; real time by default, as fast as the pipeline takes
    it when `realtime=False` (tests, `--feed`). Calls `on_done` at the end."""

    def __init__(self, path: str, on_frames: Frames, on_error: Error,
                 on_done: Callable[[], None] | None = None, realtime: bool = True):
        self.path = path
        self._on_frames, self._on_error, self._on_done = on_frames, on_error, on_done
        self.realtime = realtime
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None

    def start(self):
        if self._thread is not None:
            return
        self._thread = threading.Thread(target=self._run, name="feed-wav", daemon=True)
        self._thread.start()

    def _run(self):
        from .notes import read_wav

        try:
            samples = read_wav(Path(self.path))
        except Exception as e:  # noqa: BLE001
            self._on_error(f"Can't read {self.path}: {e}")
            return
        started = time.monotonic()
        fed = 0
        for at in range(0, samples.size, BLOCK):
            if self._stop.is_set():
                return
            block = np.ascontiguousarray(samples[at : at + BLOCK])
            self._on_frames(block)
            fed += block.size
            if self.realtime:
                due = started + fed / SAMPLE_RATE
                delay = due - time.monotonic()
                if delay > 0:
                    self._stop.wait(delay)
        if self._on_done and not self._stop.is_set():
            self._on_done()

    def stop(self):
        self._stop.set()

    @property
    def running(self) -> bool:
        return self._thread is not None and not self._stop.is_set()


class GstSource(Source):
    """The GTK app's microphone, reused as-is (gi/GStreamer present)."""

    def __init__(self, on_frames: Frames, on_error: Error):
        from .audio import Microphone

        self._mic = Microphone(on_frames, on_error)

    def start(self):
        self._mic.start()

    def stop(self):
        self._mic.stop()

    @property
    def running(self) -> bool:
        return self._mic.running


class ParecSource(Source):
    """Linux without PyGObject: `parec` from pipewire-pulse, resampling in the
    server to 16 kHz mono float.

    Monitors pipe health: if no data arrives for 60 seconds (pipe stalled,
    PipeWire suspended, parec hung) it restarts the process.
    """

    ARGS = ["--raw", "--format=float32le", f"--rate={SAMPLE_RATE}", "--channels=1", "--latency-msec=50"]
    READ_TIMEOUT = 5        # seconds for select on the pipe
    HEARTBEAT_SILENCE = 60  # seconds with no data before restarting

    def __init__(self, on_frames: Frames, on_error: Error):
        self._on_frames, self._on_error = on_frames, on_error
        self._proc: subprocess.Popen | None = None
        self._thread: threading.Thread | None = None
        self._stop = threading.Event()
        self._last_data: float = 0.0

    def start(self):
        if self._proc is not None:
            return
        self._spawn()

    def _spawn(self):
        parec = shutil.which("parec")
        if parec is None:
            self._on_error("parec is not installed (install pipewire-pulse or use the Flatpak)")
            return
        try:
            self._proc = subprocess.Popen(
                [parec, *self.ARGS], stdout=subprocess.PIPE, stderr=subprocess.PIPE, bufsize=0
            )
        except OSError as e:
            self._on_error(f"Could not start parec: {e}")
            return
        self._last_data = time.monotonic()
        self._stop.clear()
        if self._thread is None or not self._thread.is_alive():
            self._thread = threading.Thread(target=self._run, name="parec", daemon=True)
            self._thread.start()

    def _run(self):
        import select

        assert self._proc and self._proc.stdout
        size = BLOCK * 4
        fd = self._proc.stdout.fileno()
        while not self._stop.is_set():
            ready, _, _ = select.select([fd], [], [], self.READ_TIMEOUT)
            if not ready:
                # Nothing from parec for READ_TIMEOUT seconds: check watchdog.
                if time.monotonic() - self._last_data >= self.HEARTBEAT_SILENCE:
                    self._on_error("parec stalled — restarting")
                    self._restart()
                    return
                continue
            data = os.read(fd, size)
            if not data:
                break
            if len(data) % 4:
                continue
            self._last_data = time.monotonic()
            self._on_frames(np.frombuffer(data, dtype="<f4").copy())
        self._stop.set()

    def _restart(self):
        self._kill()
        if not self._stop.is_set():
            self._spawn()

    def _kill(self):
        proc = self._proc
        self._proc = None
        if proc is None:
            return
        try:
            proc.terminate()
            proc.wait(timeout=2)
        except Exception:  # noqa: BLE001
            try:
                proc.kill()
                proc.wait(timeout=1)
            except Exception:  # noqa: BLE001
                pass

    def stop(self):
        self._stop.set()
        self._kill()

    @property
    def running(self) -> bool:
        return self._proc is not None


class LinearResampler:
    """Block-wise linear resampling to 16 kHz, keeping its position between blocks.

    Speech recognition is forgiving, and this keeps a Mac input at the rate the
    device offers (44.1/48 kHz) without pulling in another dependency.
    """

    def __init__(self, source_rate: int, target_rate: int = SAMPLE_RATE):
        self.step = source_rate / target_rate
        self.pos = 0.0
        self._tail = np.zeros(1, np.float32)

    def process(self, block: np.ndarray) -> np.ndarray:
        data = np.concatenate((self._tail, block.astype(np.float32))) if block.size else self._tail
        n = int(np.floor((data.size - 1 - self.pos) / self.step)) + 1 if data.size > 1 else 0
        if n <= 0:
            self.pos -= data.size - 1
            self._tail = data[-1:]
            return np.zeros(0, np.float32)
        index = self.pos + np.arange(n) * self.step
        out = np.interp(index, np.arange(data.size), data).astype(np.float32)
        self.pos = index[-1] + self.step - (data.size - 1)
        self._tail = data[-1:]
        return out


class SounddeviceSource(Source):
    """macOS: CoreAudio through PortAudio (the `sounddevice` wheel bundles it)."""

    def __init__(self, on_frames: Frames, on_error: Error):
        self._on_frames, self._on_error = on_frames, on_error
        self._stream = None
        self._resampler: LinearResampler | None = None

    def start(self):
        if self._stream is not None:
            return
        try:
            import sounddevice as sd
        except Exception as e:  # noqa: BLE001
            self._on_error(f"sounddevice isn't installed: {e}")
            return
        try:
            device = sd.query_devices(kind="input")
            rate = int(device.get("default_samplerate") or 48000)
            self._resampler = LinearResampler(rate)
            self._stream = sd.InputStream(
                samplerate=rate, channels=1, dtype="float32",
                blocksize=max(256, rate // 20), callback=self._callback,
            )
            self._stream.start()
        except Exception as e:  # noqa: BLE001
            self._stream = None
            self._on_error(f"Can't open the microphone: {e}")

    def _callback(self, indata, frames, time_info, status):
        if status:
            # Overflows are harmless for a transcriber; only report hard errors.
            pass
        assert self._resampler is not None
        self._on_frames(self._resampler.process(indata[:, 0].copy()))

    def stop(self):
        stream, self._stream = self._stream, None
        if stream is not None:
            try:
                stream.stop()
                stream.close()
            except Exception:  # noqa: BLE001
                pass

    @property
    def running(self) -> bool:
        return self._stream is not None


def _has_gi() -> bool:
    try:
        import gi  # noqa: F401
        return True
    except Exception:  # noqa: BLE001
        return False


def open_source(on_frames: Frames, on_error: Error, file: str | None = None,
                realtime: bool = True, on_done: Callable[[], None] | None = None) -> Source:
    """The best source for this machine: file, GStreamer, parec, sounddevice."""
    if file:
        return FileSource(file, on_frames, on_error, on_done=on_done, realtime=realtime)
    if _has_gi():
        return GstSource(on_frames, on_error)
    if os.name == "posix" and shutil.which("parec"):
        return ParecSource(on_frames, on_error)
    try:
        import sounddevice  # noqa: F401
        return SounddeviceSource(on_frames, on_error)
    except Exception:  # noqa: BLE001
        pass
    raise RuntimeError(
        "No microphone source: install the Flatpak (GStreamer), pipewire-pulse (parec), "
        "or `pip install sounddevice` (macOS)."
    )
