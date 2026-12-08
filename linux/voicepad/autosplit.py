"""When to start a new note automatically while recording (AutoSplit.kt)."""

from dataclasses import dataclass

PAUSE_SECONDS = 0.7   # a pause at least this long is a good place to split
GRACE_SECONDS = 60    # split regardless if nobody pauses this long past the interval


@dataclass(frozen=True)
class AutoSplit:
    key: str
    label: str
    badge: str | None
    silence_seconds: int | None
    every_minutes: int | None

    def should_split(self, note_start: int, now: int, speaking: bool, last_voice_at: int | None, rate: int) -> bool:
        """Positions are in samples at `rate`; `last_voice_at` is the last moment
        speech was heard in this note (None: nothing yet)."""
        # Never split off a note with nothing said in it.
        if last_voice_at is None:
            return False
        if speaking:
            return self.every_minutes is not None and \
                now - note_start >= (self.every_minutes * 60 + GRACE_SECONDS) * rate
        if self.silence_seconds is not None:
            return now - last_voice_at >= self.silence_seconds * rate
        if self.every_minutes is not None:
            # At the first pause after the interval, so no word gets cut.
            return now - note_start >= self.every_minutes * 60 * rate and \
                now - last_voice_at >= PAUSE_SECONDS * rate
        return False

    def seconds_until_split(self, note_start: int, now: int, speaking: bool, last_voice_at: int | None,
                            rate: int) -> float | None:
        """How long until the rule fires, or None when it is not counting.

        A silence rule counts down the pause (and stops while a voice is
        heard); an every-N-minutes rule counts down the interval, and the
        grace period while someone is still talking."""
        if last_voice_at is None:
            return None
        if speaking:
            if self.every_minutes is None:
                return None
            return max(0.0, (self.every_minutes * 60 + GRACE_SECONDS) - (now - note_start) / rate)
        if self.silence_seconds is not None:
            return max(0.0, self.silence_seconds - (now - last_voice_at) / rate)
        if self.every_minutes is not None:
            return max(0.0, self.every_minutes * 60 - (now - note_start) / rate)
        return None


OFF = AutoSplit("OFF", "Off", None, None, None)
#: Key the "any number of seconds" choice is stored under; the value lives in
#: its own setting, so the rule survives a restart.
CUSTOM = "SILENCE_CUSTOM"
MAX_CUSTOM_SECONDS = 3600
DEFAULT_CUSTOM_SECONDS = 5

CHOICES = [
    OFF,
    AutoSplit("SILENCE_2S", "After 2 s of silence", "2s", 2, None),
    AutoSplit("SILENCE_3S", "After 3 s of silence", "3s", 3, None),
    AutoSplit("SILENCE_5S", "After 5 s of silence", "5s", 5, None),
    AutoSplit("SILENCE_10S", "After 10 s of silence", "10s", 10, None),
    AutoSplit("SILENCE_30S", "After 30 s of silence", "30s", 30, None),
    AutoSplit("EVERY_5_MIN", "Every 5 minutes", "5m", None, 5),
    AutoSplit("EVERY_15_MIN", "Every 15 minutes", "15m", None, 15),
    AutoSplit("EVERY_30_MIN", "Every 30 minutes", "30m", None, 30),
]
BY_KEY = {c.key: c for c in CHOICES}


def clamp_seconds(seconds: int | float) -> int:
    return max(1, min(MAX_CUSTOM_SECONDS, int(round(seconds))))


def custom(seconds: int | float = DEFAULT_CUSTOM_SECONDS) -> AutoSplit:
    """A rule with any number of seconds, not just the presets."""
    s = clamp_seconds(seconds)
    return AutoSplit(CUSTOM, f"After {s} s of silence", f"{s}s", s, None)


def from_key(key: str, seconds: int | float | None = None) -> AutoSplit:
    """The rule a stored key names; the custom key needs its saved seconds."""
    if key == CUSTOM:
        return custom(DEFAULT_CUSTOM_SECONDS if seconds is None else seconds)
    return BY_KEY.get(key, DEFAULT)


# Until the user picks one: a new note after each 5-second pause.
DEFAULT = BY_KEY["SILENCE_5S"]
