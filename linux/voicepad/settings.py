"""User settings, kept as settings.json next to the notes."""

import json

from . import autosplit, models, paths


class Settings:
    def __init__(self):
        self._file = paths.data_dir() / "settings.json"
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
    def auto_split(self) -> autosplit.AutoSplit:
        return autosplit.BY_KEY.get(self._data.get("autoSplit", ""), autosplit.DEFAULT)

    @auto_split.setter
    def auto_split(self, mode: autosplit.AutoSplit):
        self._set("autoSplit", mode.key)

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
