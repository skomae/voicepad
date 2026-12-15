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

Off by default: a dictionary.txt on disk does nothing — neither a transcript nor
the edit flow's word offer — until the terminal app's `dictionaryEnabled`
setting in settings.json is turned on.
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

#: One gate for every dictionary path (rule application, the edit flow's word
#: offer, adding rules). Off until a caller turns it on from the
#: `dictionaryEnabled` setting, so nothing can bypass it.
_enabled: bool = False


def enabled() -> bool:
    return _enabled


def set_enabled(on: bool):
    global _enabled
    _enabled = bool(on)


@dataclass(frozen=True)
class Rule:
    spoken: str
    canonical: str
    pattern: re.Pattern[str]


#: Where the dictionary lives. The terminal app sets this when it is handed a
#: data directory of its own, so a note's words land beside those notes.
_base: Path | None = None


def use_base(base: Path | None):
    global _base
    _base = base


def path() -> Path:
    return (_base or paths.data_dir()) / NAME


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


WORD = re.compile(r"[\w][\w'’\-]*", re.UNICODE)


def words(text: str) -> list[str]:
    """The words of `text` as written, without surrounding punctuation."""
    out = []
    for match in WORD.finditer(text):
        word = match.group(0).rstrip("'’-")
        if word:
            out.append(word)
    return out


def _strip_possessive(word: str) -> str:
    for suffix in ("'s", "’s"):
        if word.endswith(suffix) and len(word) > len(suffix):
            return word[: -len(suffix)]
    return word


def new_words(before: str, after: str, known=()) -> list[str]:
    """The words an edit brought in: in `after` but not in `before`.

    In the order they first appear, each once. Case matters — "iphone" corrected
    to "iPhone" is a new word — plain numbers do not count, a possessive offers
    its word ("Kubernetes's" offers "Kubernetes"), and anything the dictionary
    already knows is left out.
    """
    if not enabled():
        return []
    old = {_strip_possessive(w) for w in words(before)}
    skip = set(known)
    out: list[str] = []
    for word in words(after):
        word = _strip_possessive(word)
        if word in old or word in skip or not any(c.isalpha() for c in word):
            continue
        if word not in out:
            out.append(word)
    return out


def known() -> set[str]:
    """Every spelling the dictionary already holds, as written."""
    rules = load()
    return {r.canonical for r in rules} | {r.spoken for r in rules}


def add(spoken) -> list[str]:
    """Appends a rule for each of `spoken` the file does not have yet.

    A bare word means "always spell it like this", which is what an edit that
    corrects a name is asking for. Returns what was actually added.
    """
    if not enabled():
        return []
    have = known()
    fresh: list[str] = []
    for word in spoken:
        word = word.strip()
        if word and word not in have:
            fresh.append(word)
            have.add(word)
    if not fresh:
        return []
    with open(path(), "a", encoding="utf-8") as handle:
        handle.write("".join(f"{word}\n" for word in fresh))
    global _cache
    _cache = None
    return fresh


def apply(text: str, rules: list[Rule] | None = None) -> str:
    """Spells `text` the way the dictionary says. Idempotent. Off means off."""
    if not enabled():
        return text
    for rule in load() if rules is None else rules:
        # A callable makes the replacement literal: a backslash in the canonical
        # spelling must not be read as a group escape or control character.
        text = rule.pattern.sub(lambda _match, c=rule.canonical: c, text)
    return text
