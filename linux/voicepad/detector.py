"""Port of SpeechDetector.kt: Silero VAD over a 16 kHz stream."""

import numpy as np
import sherpa_onnx

from . import SAMPLE_RATE
from .chunks import Span

WINDOW = 512
#: Silero gate with the pre-VAD normalizer ON (the default): the normalizer
#: brings quiet room noise up near the speech level, and Silero's 0.5 boundary
#: then reads the boosted noise between utterances as continuous speech. At
#: normal and rescued input levels 0.65 keeps a clean utterance's boundaries
#: unchanged while still finding the pause. For sub-floor quiet speech the
#: normalizer leaves at gain 1.0 this threshold clips the onset later than 0.5
#: did (measured: clean -40 dB amplitude scaling onset 0.33 s -> 1.54 s;
#: -50 dB 1.09 s -> 1.80 s). Kept as the better trade-off for normalized room
#: noise.
NORMALIZED_THRESHOLD = 0.65
#: Silero gate with the normalizer OFF (`audioPrefilter` false): raw audio is
#: fed to the VAD exactly as 0.3.3 did, and the original 0.5 boundary is part
#: of that behaviour. The choice is coupled to the prefilter setting on
#: purpose — Session picks this threshold when prefiltering is off and
#: NORMALIZED_THRESHOLD when it is on; 0.65 on raw audio would clip quiet
#: speech onsets for no reason, and 0.5 on boosted noise merges utterances.
RAW_THRESHOLD = 0.5


class SpeechDetector:
    """Feed audio in order; each utterance comes back once the pause after it is
    long enough, positioned from the first sample fed since `reset`.

    Not thread-safe: one instance per stream.
    """

    def __init__(self, model_path: str, threshold: float | None = None):
        # The threshold is set per instance by Session (audioPrefilter on ->
        # NORMALIZED_THRESHOLD, off -> RAW_THRESHOLD); see the constants above.
        self.threshold = NORMALIZED_THRESHOLD if threshold is None else float(threshold)
        config = sherpa_onnx.VadModelConfig()
        config.silero_vad.model = model_path
        config.silero_vad.threshold = self.threshold
        # A quarter-second gap ends an utterance: short enough to keep a switch
        # between languages out of one model call, long enough not to cut
        # between words.
        config.silero_vad.min_silence_duration = 0.25
        config.silero_vad.min_speech_duration = 0.25
        # Longer speech without a pause is split at its quietest point.
        config.silero_vad.max_speech_duration = 20
        config.silero_vad.window_size = WINDOW
        config.sample_rate = SAMPLE_RATE
        config.num_threads = 1
        self._vad = sherpa_onnx.VoiceActivityDetector(config, buffer_size_in_seconds=60)
        self._leftover = np.zeros(0, dtype=np.float32)

    @property
    def in_speech(self) -> bool:
        return self._vad.is_speech_detected()

    def feed(self, samples: np.ndarray) -> list[Span]:
        """Passes audio on in exact 512-sample windows: larger blocks shift and
        merge the utterances the detector reports."""
        data = np.concatenate([self._leftover, samples]) if self._leftover.size else samples
        whole = data.size // WINDOW * WINDOW
        for at in range(0, whole, WINDOW):
            self._vad.accept_waveform(data[at : at + WINDOW])
        self._leftover = data[whole:].copy()
        return self._drain()

    def flush(self) -> list[Span]:
        """Ends the stream, returning any utterance still open."""
        if self._leftover.size:
            self._vad.accept_waveform(self._leftover)
        self._leftover = np.zeros(0, dtype=np.float32)
        self._vad.flush()
        return self._drain()

    def reset(self):
        self._vad.reset()
        self._leftover = np.zeros(0, dtype=np.float32)

    def _drain(self) -> list[Span]:
        out = []
        while not self._vad.empty():
            seg = self._vad.front
            out.append(Span(int(seg.start), int(seg.start) + len(seg.samples)))
            self._vad.pop()
        return out
