"""How far behind the recogniser is (Backlog.kt).

Audio is written to disk whether or not the model keeps up, so a slow model
costs time rather than content. What it costs is trust: the preview stops
growing, and nothing says whether the pause is a quiet room or a model twenty
seconds behind.

The measure is the age of the oldest finished utterance still waiting for a
model call. Below NOTICE_SECONDS it is not backlog: Whisper is fed whole
utterances, and a long one plus its decode is ordinary, not "behind".
"""

NOTICE_SECONDS = 20


def behind_seconds(now: float, oldest_waiting_start: float | None) -> int:
    """Seconds of finished speech waiting for a model call, or 0 while the
    recogniser keeps up. Both times are on the same clock, in seconds."""
    if oldest_waiting_start is None:
        return 0
    waiting = int(now - oldest_waiting_start)
    return waiting if waiting >= NOTICE_SECONDS else 0
