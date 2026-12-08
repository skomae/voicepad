"""The visualizer's frequency bands: shape, scale, and direction."""

import sys
from pathlib import Path

import numpy as np

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad import spectrum  # noqa: E402

passed = failed = 0


def check(name, ok, detail=""):
    global passed, failed
    if ok:
        passed += 1
        print(f"ok   {name}")
    else:
        failed += 1
        print(f"FAIL {name}  — {detail}")


RATE = spectrum.SAMPLE_RATE


def tone(hz: float, seconds: float = 1.0, amplitude: float = 0.3) -> np.ndarray:
    t = np.arange(0, seconds, 1 / RATE, dtype=np.float32)
    return (amplitude * np.sin(2 * np.pi * hz * t)).astype(np.float32)


def bands_for(signal: np.ndarray) -> np.ndarray:
    analyser = spectrum.Spectrum()
    result = None
    for start in range(0, len(signal) - spectrum.SIZE + 1, 512):
        result = analyser.push(signal[start:start + spectrum.SIZE])
    assert result is not None, "the signal is shorter than a window"
    return result


edges = np.geomspace(spectrum.LOW_HZ, spectrum.HIGH_HZ, spectrum.BANDS + 1)
centres = (edges[:-1] + edges[1:]) / 2


def nearest(hz: float) -> int:
    return int(np.argmin(np.abs(centres - hz)))


analyser = spectrum.Spectrum()
check("nothing is reported before a full window",
      analyser.push(tone(440, 0.05)) is None)

low = bands_for(tone(150))
high = bands_for(tone(3000))
check("a band array comes back for a full window",
      len(low) == spectrum.BANDS and len(high) == spectrum.BANDS,
      f"{len(low)}")
check("a 150 Hz tone peaks at the low end",
      int(np.argmax(low)) <= nearest(300), f"peak band {int(np.argmax(low))}")
check("a 3 kHz tone peaks at the high end",
      int(np.argmax(high)) >= nearest(1500), f"peak band {int(np.argmax(high))}")
check("the two tones peak in different bands",
      int(np.argmax(low)) != int(np.argmax(high)))

quiet = bands_for(tone(440, amplitude=0.005))
loud = bands_for(tone(440, amplitude=0.4))
check("a loud tone is taller than a quiet one",
      float(np.max(loud)) > float(np.max(quiet)) + 0.2,
      f"{float(np.max(loud)):.2f} vs {float(np.max(quiet)):.2f}")
check("levels stay inside 0..1",
      float(np.min(loud)) >= 0.0 and float(np.max(loud)) <= 1.0,
      f"{float(np.min(loud)):.2f}..{float(np.max(loud)):.2f}")

silence = bands_for(np.zeros(RATE, dtype=np.float32))
check("silence sits at the floor", float(np.max(silence)) < 0.05, f"{float(np.max(silence)):.3f}")

analyser = spectrum.Spectrum()
analyser.push(np.zeros(spectrum.SIZE, dtype=np.float32))
analyser.reset()
check("reset forgets the window", analyser.push(tone(440, 0.05)) is None)

print(f"\n{passed} passed, {failed} failed")
sys.exit(1 if failed else 0)
