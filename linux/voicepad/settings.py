"""User settings, kept as settings.json next to the notes."""

import json

from . import autosplit, cleanup, models, paths


class Settings:
    def __init__(self, base=None):
        self._file = (base or paths.data_dir()) / "settings.json"
        try:
            self._data = json.loads(self._file.read_text())
        except (OSError, ValueError):
            self._data = {}

    def _set(self, key, value):
        self._data[key] = value
        tmp = self._file.with_suffix(".tmp")
        tmp.write_text(json.dumps(self._data, indent=2))
        tmp.replace(self._file)

    @property
    def language(self) -> str:
        """The language to listen for; "" lets the model decide. English unless
        the user says otherwise."""
        return str(self._data.get("language", DEFAULT_LANGUAGE)).strip().lower()

    @language.setter
    def language(self, value: str):
        self._set("language", value.strip().lower())

    @property
    def engine(self) -> models.EngineChoice:
        return models.BY_KEY.get(self._data.get("engine", ""), models.DEFAULT)

    @engine.setter
    def engine(self, choice: models.EngineChoice):
        self._set("engine", choice.key)

    @property
    def copy_when_done(self) -> bool:
        return self._data.get("copyWhenDone", True)

    @copy_when_done.setter
    def copy_when_done(self, value: bool):
        self._set("copyWhenDone", value)

    @property
    def record_on_open(self) -> bool:
        return self._data.get("recordOnOpen", True)

    @record_on_open.setter
    def record_on_open(self, value: bool):
        self._set("recordOnOpen", value)

    @property
    def separate_speakers(self) -> bool:
        """Tell voices apart in new notes ("Speaker 1:", "Speaker 2:"…). Off by default."""
        return self._data.get("separateSpeakers", False)

    @separate_speakers.setter
    def separate_speakers(self, value: bool):
        self._set("separateSpeakers", value)

    @property
    def final_pass(self) -> bool:
        """Re-transcribe each finished note with Qwen3-ASR for accuracy, on a
        background thread, appending a FINAL_PASS revision. Off by default."""
        return self._data.get("finalPass", False)

    @final_pass.setter
    def final_pass(self, value: bool):
        self._set("finalPass", value)

    @property
    def audio_prefilter(self) -> bool:
        """Normalise the microphone input before VAD/ASR (boost-only toward
        RMS 0.08, the 0.3.4 behavior). On by default; false feeds the raw
        audio straight to the detector and the model, as 0.3.3 did, and drops
        the VAD gate back to 0.5."""
        return self._data.get("audioPrefilter", True)

    @audio_prefilter.setter
    def audio_prefilter(self, value: bool):
        self._set("audioPrefilter", value)

    @property
    def dictionary_enabled(self) -> bool:
        """Apply dictionary.txt to transcripts and offer edit words for it.
        Off by default: the dictionary stays in the code but unused until
        `dictionaryEnabled` is set to true in settings.json."""
        return self._data.get("dictionaryEnabled", False)

    @dictionary_enabled.setter
    def dictionary_enabled(self, value: bool):
        self._set("dictionaryEnabled", value)

    @property
    def auto_split(self) -> autosplit.AutoSplit:
        return autosplit.from_key(self._data.get("autoSplit", ""), self._data.get("autoSplitSeconds"))

    @auto_split.setter
    def auto_split(self, mode: autosplit.AutoSplit):
        self._set("autoSplit", mode.key)
        if mode.key == autosplit.CUSTOM and mode.silence_seconds is not None:
            self._set("autoSplitSeconds", mode.silence_seconds)

    @property
    def custom_auto_split_seconds(self) -> int | None:
        """The last number of seconds picked for the custom auto-split rule."""
        value = self._data.get("autoSplitSeconds")
        return autosplit.clamp_seconds(value) if isinstance(value, (int, float)) else None

    @property
    def paste_when_done(self) -> bool:
        return self._data.get("pasteWhenDone", False)

    @paste_when_done.setter
    def paste_when_done(self, value: bool):
        self._set("pasteWhenDone", value)

    @property
    def paste_token(self) -> str | None:
        """The RemoteDesktop portal's restore token, so GNOME asks only once."""
        return self._data.get("pasteRestoreToken")

    @paste_token.setter
    def paste_token(self, value: str):
        self._set("pasteRestoreToken", value)

    @property
    def waveform_style(self) -> str:
        """\"spectrum\" (braille analyser) or \"level\" (simple VU bar)."""
        return self._data.get("waveformStyle", "level")

    @waveform_style.setter
    def waveform_style(self, value: str):
        self._set("waveformStyle", value)

    @property
    def record_shortcut(self) -> str:
        return self._data.get("recordShortcut", "<Ctrl>R")

    @record_shortcut.setter
    def record_shortcut(self, value: str):
        self._set("recordShortcut", value)

    @property
    def paste_shortcut(self) -> str:
        return self._data.get("pasteShortcut", "")

    @paste_shortcut.setter
    def paste_shortcut(self, value: str):
        self._set("pasteShortcut", value)

    @property
    def copy_shortcut(self) -> str:
        return self._data.get("copyShortcut", "")

    @copy_shortcut.setter
    def copy_shortcut(self, value: str):
        self._set("copyShortcut", value)

    # Automatic clean-up, with the Android app's keys.
    def cleanup_age(self, action: str) -> "cleanup.AutoAge":
        return cleanup.AGE_BY_KEY.get(self._data.get(_CLEANUP_KEYS[action], ""), _CLEANUP_DEFAULTS[action])

    def set_cleanup_age(self, action: str, age: "cleanup.AutoAge"):
        self._set(_CLEANUP_KEYS[action], age.key)


# Until changed: English, empty notes go at once, recordings after an hour,
# nothing is compressed.
DEFAULT_LANGUAGE = "en"


_CLEANUP_DEFAULTS = {
    cleanup.DELETE_EMPTY: cleanup.AGE_BY_KEY["NOW"],
    cleanup.DELETE_AUDIO: cleanup.AGE_BY_KEY["HOURS_1"],
    cleanup.COMPRESS: cleanup.OFF,
}
_CLEANUP_KEYS = {
    cleanup.DELETE_EMPTY: "autoDeleteEmpty",
    cleanup.DELETE_AUDIO: "autoDeleteAudio",
    cleanup.COMPRESS: "autoCompress",
}
