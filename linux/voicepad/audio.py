"""Microphone capture through GStreamer (PipeWire/PulseAudio), resampled to 16 kHz mono float."""

import os
from typing import Callable

import gi
import numpy as np

gi.require_version("Gst", "1.0")
gi.require_version("GstApp", "1.0")
from gi.repository import Gst  # noqa: E402

from . import APP_NAME, SAMPLE_RATE  # noqa: E402

Gst.init(None)


class Microphone:
    """Calls `on_frames` on GStreamer's streaming thread with ~50 ms blocks."""

    def __init__(self, on_frames: Callable[[np.ndarray], None], on_error: Callable[[str], None]):
        self._on_frames = on_frames
        self._on_error = on_error
        self._pipeline = None

    def start(self):
        if self._pipeline is not None:
            return
        source = "pulsesrc" if Gst.ElementFactory.find("pulsesrc") else "autoaudiosrc"
        sync = "false"
        # Development aid: play a WAV in real time instead of the microphone.
        fake = os.environ.get("VOICEPAD_MIC_FILE")
        if fake:
            source, sync = "filesrc name=file ! wavparse", "true"
        self._pipeline = Gst.parse_launch(
            f"{source} name=src ! queue ! audioconvert ! audioresample ! "
            f"audio/x-raw,format=F32LE,rate={SAMPLE_RATE},channels=1,layout=interleaved ! "
            f"appsink name=sink emit-signals=true sync={sync} max-buffers=100 drop=false"
        )
        src = self._pipeline.get_by_name("src")
        if fake:
            self._pipeline.get_by_name("file").set_property("location", fake)
        if source == "pulsesrc":
            src.set_property("buffer-time", 50_000)
            src.set_property("latency-time", 10_000)
            # Shows up as the app's name in the sound settings' recording list.
            props = Gst.Structure.new_from_string(f"props,media.role=production,application.name={APP_NAME}")
            src.set_property("stream-properties", props)
        sink = self._pipeline.get_by_name("sink")
        sink.connect("new-sample", self._sample)
        bus = self._pipeline.get_bus()
        bus.add_signal_watch()
        bus.connect("message::error", self._error)
        self._pipeline.set_state(Gst.State.PLAYING)

    def stop(self):
        if self._pipeline is None:
            return
        self._pipeline.set_state(Gst.State.NULL)
        self._pipeline.get_bus().remove_signal_watch()
        self._pipeline = None

    @property
    def running(self) -> bool:
        return self._pipeline is not None

    def _sample(self, sink):
        sample = sink.emit("pull-sample")
        buf = sample.get_buffer()
        ok, info = buf.map(Gst.MapFlags.READ)
        if ok:
            try:
                frames = np.frombuffer(info.data, dtype="<f4").copy()
            finally:
                buf.unmap(info)
            self._on_frames(frames)
        return Gst.FlowReturn.OK

    def _error(self, _bus, message):
        err, _debug = message.parse_error()
        self.stop()
        self._on_error(err.message)


class Player:
    """Plays one saved recording at a time."""

    def __init__(self, on_done: Callable[[], None]):
        self._bin = Gst.ElementFactory.make("playbin", None)
        self._on_done = on_done
        bus = self._bin.get_bus()
        bus.add_signal_watch()
        bus.connect("message::eos", lambda *_: self.stop())
        bus.connect("message::error", lambda *_: self.stop())
        self.playing: str | None = None

    def play(self, path: str, key: str):
        self.stop()
        self._bin.set_property("uri", Gst.filename_to_uri(path))
        self._bin.set_state(Gst.State.PLAYING)
        self.playing = key

    def stop(self):
        was = self.playing
        self._bin.set_state(Gst.State.NULL)
        self.playing = None
        if was:
            self._on_done()
