"""Catches a transcript that ran away (TranscriptGuard.kt).

Asked for five seconds of audio, a model can return two hundred words: a decoder
loop ("all all all…", "some use of some use of…") that keeps emitting until a
token or time limit stops it. Nothing downstream checks the text against the
audio, so the loop would be committed into the note as words the user never
said — and the bogus word count would also defeat the "no speech" check.

Two rules, both deliberately conservative, because dropping a real word is worse
than keeping a wrong one:

- Rate: keep only as many words as the fastest plausible speaker could have
  produced in that much audio, and drop the tail. Fast talkers reach about five
  words per second; six and a half leaves room for the model splitting one word
  into two, plus a fixed margin so a short fast utterance is never touched.
- Loop: a phrase of four or more words repeated immediately after itself is kept
  once. Shorter repeats are real speech ("no no no"), so they are left alone.
"""

MAX_WORDS_PER_SECOND = 6.5
WORD_MARGIN = 6
MIN_REPEATED_WORDS = 4
MAX_REPEATED_WORDS = 12


def max_words(seconds: float) -> int:
    """The most words `seconds` of audio can plausibly hold."""
    return int(max(seconds, 0.0) * MAX_WORDS_PER_SECOND) + WORD_MARGIN


def clean(text: str, seconds: float) -> str:
    """`text` as it should be kept: loops collapsed, runaway tail cut, and
    anything else returned exactly as it arrived (whitespace included).

    Text without spaces — Chinese, Japanese — is left alone: there is no word
    count to judge it by, and a wrong guess there would cut real characters."""
    if not text or text.isspace():
        return text
    words = text.split()
    if len(words) < MIN_REPEATED_WORDS:
        return text
    kept = _collapse_loops(words)
    limit = max_words(seconds)
    if len(kept) > limit:
        kept = kept[:limit]
    if len(kept) == len(words):
        return text
    return " ".join(kept)


def _collapse_loops(words: list[str]) -> list[str]:
    """Drops a phrase that repeats itself back to back, keeping the first copy
    and whatever follows the last."""
    out: list[str] = []
    i = 0
    while i < len(words):
        longest = min(MAX_REPEATED_WORDS, len(out), len(words) - i)
        for n in range(longest, MIN_REPEATED_WORDS - 1, -1):
            if out[-n:] == words[i : i + n]:
                i += n
                break
        else:
            out.append(words[i])
            i += 1
    return out
