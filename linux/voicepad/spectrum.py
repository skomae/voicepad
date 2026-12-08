"""Frequency bands for the visualizer, in dB.

The amplifier-style display in the window is a spectrum, not a loudness meter:
each column is a slice of the audio spectrum, so a voice shows its shape (bass
of a vowel, hiss of an s) instead of one number. The analyser keeps a window of
audio, runs an FFT, folds the bins into logarithmically spaced bands, and
returns each band's level scaled 0..1.

`push()` returns None until it has a full window; callers just skip that frame.
"""

import numpy as np

SAMPLE_RATE = 16000
SIZE = 2048          # ~128 ms: enough resolution to separate 90 Hz from 120 Hz
BANDS = 96           # fine; the widget resamples to however many cells fit
LOW_HZ, HIGH_HZ = 80.0, 7600.0
FLOOR_DB, CEIL_DB = -70.0, -10.0

RELEASE = 0.82       # bars fall at this rate per frame, and rise instantly


class Spectrum:
    def __init__(self, bands: int = BANDS):
        self.bands = bands
        self._window = np.hanning(SIZE).astype(np.float32)
        freqs = np.fft.rfftfreq(SIZE, 1 / SAMPLE_RATE)
        edges = np.geomspace(LOW_HZ, HIGH_HZ, bands + 1)
        self._slices = []
        for low, high in zip(edges, edges[1:]):
            mask = (freqs >= low) & (freqs < high)
            if not mask.any():  # a band narrower than a bin: take the nearest
                mask = np.zeros_like(freqs, dtype=bool)
                mask[int(np.argmin(np.abs(freqs - (low + high) / 2)))] = True
            self._slices.append(mask)
        self._tail = np.zeros(0, dtype=np.float32)
        self._smooth = np.zeros(bands, dtype=np.float32)

    def reset(self):
        self._tail = np.zeros(0, dtype=np.float32)
        self._smooth = np.zeros(self.bands, dtype=np.float32)

    def push(self, samples: np.ndarray) -> np.ndarray | None:
        """Bands 0..1 for the latest audio, or None until a full window exists."""
        if samples.size:
            self._tail = np.concatenate((self._tail, samples.astype(np.float32, copy=False)))[-SIZE:]
        if self._tail.size < SIZE:
            return None
        spectrum = np.abs(np.fft.rfft(self._tail * self._window)) / (SIZE / 2)
        db = 20 * np.log10(np.maximum(spectrum, 1e-7))
        levels = np.array([db[mask].max() for mask in self._slices], dtype=np.float32)
        scaled = np.clip((levels - FLOOR_DB) / (CEIL_DB - FLOOR_DB), 0.0, 1.0)
        rising = scaled > self._smooth
        self._smooth = np.where(rising, scaled, self._smooth * RELEASE + scaled * (1 - RELEASE))
        return self._smooth
