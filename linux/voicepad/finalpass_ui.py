"""The window's final pass decisions, without a widget or a GTK import.

Turning the Preferences switch on, the model row beneath it, and the word a note
carries while the polish thread is working on it are three small questions. They
live here as plain functions so a machine with no GTK can still test them;
window.py only paints the answers.

The rule the feature rests on: a note never starts a download. The model is
~937 MB and the switch is the one place it is ever fetched — the same contract
as the terminal app's settings screen.
"""

from dataclasses import dataclass

from . import models

#: What a finished note's footer says while the polish runs. "Polished" is a
#: toast instead: the revision it appended says it better, and permanently.
POLISHING = "polishing…"


@dataclass(frozen=True)
class Toggle:
    """What moving the switch to this state means."""

    on: bool
    download: bool
    message: str


def toggle(on: bool, installed: bool) -> Toggle:
    """The switch was moved: persist `on`, and fetch the model only when it is
    missing and the user has just asked for the feature."""
    if not on:
        return Toggle(False, False, "Final pass: off")
    if installed:
        return Toggle(True, False, "Final pass: on. Applies from the next note")
    return Toggle(True, True,
                  f"Final pass: on. Downloading its model (~{models.FINAL_PASS.size_mb} MB)…")


@dataclass(frozen=True)
class ModelRow:
    """The download row under the switch: nothing to click while it is fetched
    or already here."""

    title: str
    subtitle: str
    sensitive: bool


def percent(progress: float) -> int:
    """0..100, floored: the download reports 0.999 until the last byte is here,
    so it never reads 100% while there is still something to fetch."""
    return int(min(max(progress, 0.0), 1.0) * 100)


def model_row(installed: bool, progress: float | None = None, error: str = "") -> ModelRow:
    """The row's words in its four states: missing, downloading, failed, here."""
    size = models.FINAL_PASS.size_mb
    if error:
        return ModelRow(f"Download the final pass model (~{size} MB)",
                        f"That download failed: {error}", True)
    if progress is not None:
        return ModelRow("Final pass model", f"Downloading… {percent(progress)}%", False)
    if installed:
        return ModelRow("Final pass model", "Downloaded", False)
    return ModelRow(f"Download the final pass model (~{size} MB)",
                    "Fetched once; after that a finished note is transcribed again offline", True)
