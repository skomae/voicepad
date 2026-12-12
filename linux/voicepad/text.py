"""Joining utterance text, counting words, and the final pass's guard."""

import re


def join_text(parts) -> str:
    out = ""
    for p in parts:
        p = p.strip()
        if not p:
            continue
        if out and not (_cjk(out[-1]) and _cjk(p[0])):
            out += " "
        out += p
    return out


def _cjk(ch: str) -> bool:
    return "\u3000" <= ch <= "\u9fff" or "\uf900" <= ch <= "\uffef"


# Han and kana are counted per character; everything else per whitespace token.
_HAN_KANA = re.compile(r"[\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff]")


def word_count(text: str | None) -> int:
    """How many words a text is, for the same text read aloud in any script.

    One per Han or kana character ("买牛奶" is 3), one per whitespace-separated
    token otherwise ("Buy milk" is 2). A token that mixes the two ("我的iPhone")
    counts its characters plus one for the rest."""
    total = 0
    for token in (text or "").split():
        han = len(_HAN_KANA.findall(token))
        total += han
        if han:
            rest = _HAN_KANA.sub("", token)
            if any(ch.isalnum() for ch in rest):
                total += 1
        else:
            total += 1
    return total


def polished_text_or_none(live: str, final: str) -> str | None:
    """The final pass's text when it may replace the live one, else None.

    A re-transcription only ever improves a note: a final text that is empty,
    less than half the live length, or more than twice it plus two words says
    the model misread the clip (or looped), so the live words stay."""
    final = (final or "").strip()
    live_words = word_count(live)
    final_words = word_count(final)
    if final_words == 0:
        return None
    if final_words * 2 < live_words:
        return None
    if final_words > 2 * live_words + 2:
        return None
    return final
