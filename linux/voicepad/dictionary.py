"""The user's dictionary: spellings a recogniser cannot be taught.

sherpa-onnx can bias a transducer with hotwords, but only when the model ships a
BPE vocabulary to encode them into, and none of the downloadable archives do —
Parakeet's tokens.txt rejects every word ("Cannot find ID for token VoicePad")
and the zipformer exports skip hotwords outright. So the dictionary is applied to
the transcript instead: no extra model, nothing to download, and the same rules
for every engine.

One rule per line, `#` for comments:

    voice pad => VoicePad     replace what was heard with the spelling you want
    VoicePad                  fix the casing of a word that is already right

Rules apply in file order, case-insensitively, on word boundaries, and applying
them twice changes nothing.
"""

import re
from dataclasses import dataclass
from pathlib import Path

from . import paths

#: The file, next to the notes.
NAME = "dictionary.txt"

#: (mtime, size, rules) of the last load, so an edit is picked up without a
#: restart and a dictionary that is not there costs one stat per transcript.
_cache: tuple[float, int, list["Rule"]] | None = None


@dataclass(frozen=True)
class Rule:
    spoken: str
    canonical: str
    pattern: re.Pattern[str]


def path() -> Path:
    return paths.data_dir() / NAME


def parse(text: str) -> list[Rule]:
    """The rules in a dictionary file, in order. Lines that say nothing are skipped."""
    rules: list[Rule] = []
    for line in text.splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        if "=>" in line:
            spoken, canonical = (part.strip() for part in line.split("=>", 1))
        else:
            spoken = canonical = line
        if not spoken or not canonical:
            continue
        # Word boundaries, so a rule for "App" leaves "Apple" alone; the spoken
        # form matches in any case and is replaced by the canonical spelling.
        pattern = re.compile(rf"(?<![\w]){re.escape(spoken)}(?![\w])", re.IGNORECASE)
        rules.append(Rule(spoken, canonical, pattern))
    return rules


def load() -> list[Rule]:
    """The rules on disk. An absent or unreadable file is simply empty."""
    global _cache
    try:
        stat = path().stat()
    except OSError:
        return []
    if _cache is not None and _cache[0] == stat.st_mtime and _cache[1] == stat.st_size:
        return _cache[2]
    try:
        rules = parse(path().read_text())
    except (OSError, ValueError):
        return []
    _cache = (stat.st_mtime, stat.st_size, rules)
    return rules


def apply(text: str, rules: list[Rule] | None = None) -> str:
    """Spells `text` the way the dictionary says. Idempotent."""
    for rule in load() if rules is None else rules:
        text = rule.pattern.sub(rule.canonical, text)
    return text
