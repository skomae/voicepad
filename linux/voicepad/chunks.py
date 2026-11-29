"""Port of ChunkPlanner.kt: how long audio is fed to a speech model.

- silence is trimmed: only speech (plus a little padding) is kept;
- UTTERANCES: every utterance is its own chunk (Parakeet, SenseVoice);
- LONGEST_PAUSES: utterances are packed together and a stretch too long for
  one call is split at its longest pause, then the next (Whisper);
- continuous speech longer than the limit is cut by `cut_inside`.
"""

from dataclasses import dataclass
from typing import Callable

UTTERANCES = "utterances"
LONGEST_PAUSES = "longest_pauses"


@dataclass(frozen=True)
class Span:
    """Samples [start, end)."""

    start: int
    end: int

    @property
    def length(self) -> int:
        return self.end - self.start


def length(chunk: list[Span]) -> int:
    return sum(s.length for s in chunk)


def plan(
    speech: list[Span],
    audio_end: int,
    max_length: int,
    pad: int,
    grouping: str = LONGEST_PAUSES,
    cut_inside: Callable[[int, int], int] = lambda a, b: (a + b) // 2,
) -> list[list[Span]]:
    padded = pad_without_joining(speech, audio_end, pad)
    if not padded:
        return []
    if grouping == LONGEST_PAUSES:
        return _split(padded, max_length, cut_inside)
    return [c for s in padded for c in _split([s], max_length, cut_inside)]


def pad_without_joining(speech: list[Span], audio_end: int, pad: int) -> list[Span]:
    """Up to `pad` of context either side, never more than half the pause to a neighbour."""
    merged: list[Span] = []
    for s in sorted((s for s in speech if s.length > 0), key=lambda s: s.start):
        if merged and s.start <= merged[-1].end:
            merged[-1] = Span(merged[-1].start, max(merged[-1].end, s.end))
        else:
            merged.append(s)
    out = []
    for i, s in enumerate(merged):
        before = pad if i == 0 else min(pad, (s.start - merged[i - 1].end) // 2)
        after = pad if i == len(merged) - 1 else min(pad, (merged[i + 1].start - s.end) // 2)
        out.append(Span(max(0, s.start - before), min(audio_end, s.end + after)))
    return out


def _split(group: list[Span], max_len: int, cut_inside) -> list[list[Span]]:
    if length(group) <= max_len:
        return [group]
    if len(group) == 1:
        s = group[0]
        lo = s.start + max_len * 6 // 10
        hi = s.start + max_len
        cut = min(max(cut_inside(lo, hi), lo), hi)
        return [[Span(s.start, cut)]] + _split([Span(cut, s.end)], max_len, cut_inside)
    at = max(range(len(group) - 1), key=lambda i: group[i + 1].start - group[i].end)
    return _split(group[: at + 1], max_len, cut_inside) + _split(group[at + 1 :], max_len, cut_inside)
