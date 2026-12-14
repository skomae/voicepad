"""The dictionary spells a transcript the way the user wants it.

    python linux/tests/dictionary_test.py
"""

import os
import sys
import tempfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad import dictionary  # noqa: E402


def check(name: str, ok: bool, detail: str = ""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail and not ok else ""))
    if not ok:
        sys.exit(1)


tmp = Path(tempfile.mkdtemp(prefix="vp-dict-"))
os.environ["VOICEPAD_DATA"] = str(tmp)
dictionary._cache = None

# No file at all: every transcript comes through untouched.
check("no dictionary is a no-op", dictionary.path() == tmp / "dictionary.txt"
      and dictionary.apply("anything at all") == "anything at all")
check("an absent file loads as no rules", dictionary.load() == [])

dictionary.path().write_text(
    "# names and products\n"
    "\n"
    "voice pad => VoicePad\n"
    "home brew => Homebrew\n"
    "VoicePad\n"
    "kandra => Kandra\n"
)
dictionary._cache = None
rules = dictionary.load()
check("comments and blanks are skipped", len(rules) == 4, str([r.spoken for r in rules]))
check("rules keep their order", [r.canonical for r in rules] == ["VoicePad", "Homebrew", "VoicePad", "Kandra"])

# Off by default: rules on disk do nothing until the setting enables the dictionary.
check("the dictionary is off by default", not dictionary.enabled())
check("with it off a rule leaves a transcript alone",
      dictionary.apply("open voice pad now") == "open voice pad now",
      dictionary.apply("open voice pad now"))
check("with it off an edit offers no words",
      dictionary.new_words("my voice pad", "my VoicePad") == [],
      str(dictionary.new_words("my voice pad", "my VoicePad")))
check("with it off nothing is added to the file",
      dictionary.add(["Kandra"]) == [] and
      dictionary.path().read_text().splitlines()[-1] == "kandra => Kandra",
      dictionary.path().read_text())
dictionary.set_enabled(True)
check("enabling it restores rule application",
      dictionary.apply("open voice pad now") == "open VoicePad now",
      dictionary.apply("open voice pad now"))
check("enabling it restores the word offer",
      dictionary.new_words("my voice pad", "my VoicePad") == ["VoicePad"],
      str(dictionary.new_words("my voice pad", "my VoicePad")))

# A spoken form becomes the canonical spelling, in any case it was heard in.
check("a phrase is replaced", dictionary.apply("open voice pad now") == "open VoicePad now")
check("replacement ignores the case heard", dictionary.apply("VOICE PAD and Voice Pad") == "VoicePad and VoicePad")
check("a bare word fixes only its casing", dictionary.apply("voicepad everywhere") == "VoicePad everywhere")
check("the canonical spelling is left alone", dictionary.apply("VoicePad stays") == "VoicePad stays")

# Word boundaries: a rule for a short word must not eat a longer one.
dictionary.path().write_text("App => Apple\n")
dictionary._cache = None
check("a rule does not match inside a longer word",
      dictionary.apply("the App and Apple and application") == "the Apple and Apple and application")

# A canonical form containing the spoken form must not loop.
dictionary.path().write_text("cat => category\n")
dictionary._cache = None
once = dictionary.apply("a cat sat")
check("a self-containing rule terminates", once == "a category sat", once)
check("applying it twice changes nothing", dictionary.apply(once) == once)

# Order matters: the first rule that matches wins.
dictionary.path().write_text("foo => bar\nfoo => baz\n")
dictionary._cache = None
check("the first matching rule wins", dictionary.apply("foo") == "bar")

# A bare word means "spell it exactly like this", so it only fixes casing when
# the word as written is the spelling wanted.
dictionary.path().write_text("alpha => beta\ngamma\n")
dictionary._cache = None
check("an edit is read", dictionary.apply("alpha gamma") == "beta gamma",
      dictionary.apply("alpha gamma"))
check("an unchanged file is served from cache", dictionary.load() is dictionary.load())

# An edit of the same size is still picked up: the cache keys on mtime too.
import time
time.sleep(0.01)
dictionary.path().write_text("alpha => beta\nGamma\n")
check("a same-length edit refreshes", dictionary.apply("alpha gamma") == "beta Gamma",
      dictionary.apply("alpha gamma"))

# Parsing keeps the hard cases out of the way.
check("an empty rule is skipped", dictionary.parse("=> VoicePad\nvoice pad =>\n# only a comment\n") == [])
check("a rule with no arrow is a casing rule",
      [(r.spoken, r.canonical) for r in dictionary.parse("VoicePad\n")] == [("VoicePad", "VoicePad")])
check("extra spaces around a rule are trimmed",
      [(r.spoken, r.canonical) for r in dictionary.parse("  voice   pad  =>  VoicePad  ")] ==
      [("voice   pad", "VoicePad")])

# The words an edit brought in: the same diff the phone app offers.
check("an edit's new words are the ones added",
      dictionary.new_words("my voice pad", "my VoicePad") == ["VoicePad"],
      str(dictionary.new_words("my voice pad", "my VoicePad")))
check("case alone makes a new word", dictionary.new_words("iphone", "iPhone") == ["iPhone"])
check("words that were already there are not new",
      dictionary.new_words("the note is here", "the note is here") == [],
      str(dictionary.new_words("the note is here", "the note is here")))
check("a changed word is new, an unchanged one is not",
      dictionary.new_words("the note is here", "the note is there") == ["there"],
      str(dictionary.new_words("the note is here", "the note is there")))
check("order follows first appearance, each once",
      dictionary.new_words("", "zeta alpha zeta beta") == ["zeta", "alpha", "beta"])
check("a possessive offers its word",
      dictionary.new_words("", "Kubernetes's setup") == ["Kubernetes", "setup"],
      str(dictionary.new_words("", "Kubernetes's setup")))
check("numbers are not dictionary words", dictionary.new_words("", "room 42 was quiet") == ["room", "was", "quiet"],
      str(dictionary.new_words("", "room 42 was quiet")))
check("words the dictionary knows are left out",
      dictionary.new_words("voice pad", "VoicePad", known=["VoicePad"]) == [])
check("punctuation is not part of a word",
      dictionary.new_words("", "hello, world!") == ["hello", "world"],
      str(dictionary.new_words("", "hello, world!")))

# Adding writes rules the next transcript picks up without a restart.
dictionary.path().write_text("Voicepad => VoicePad\n")
dictionary._cache = None
added = dictionary.add(["Kandra", "VoicePad", "  nuuksio  "])
check("only the new words are added", added == ["Kandra", "nuuksio"], str(added))
check("the file gained them", dictionary.path().read_text().splitlines() ==
      ["Voicepad => VoicePad", "Kandra", "nuuksio"], dictionary.path().read_text())
check("they apply at once", dictionary.apply("kandra and nuuksio") == "Kandra and nuuksio",
      dictionary.apply("kandra and nuuksio"))
check("adding the same words again adds nothing", dictionary.add(["Kandra"]) == [])
check("known() lists every spelling", {"VoicePad", "Kandra", "nuuksio", "Voicepad"} <= dictionary.known(),
      str(sorted(dictionary.known())))

# A backslash in a canonical form is literal text, never a regex template.
# `cat => \1` used to raise re.PatternError inside transcribe() and fail the note.
dictionary.path().write_text("one => \\1\ntwo => \\g<1>\nthree => \\n\nfour => C:\\new\n")
dictionary._cache = None
check("a backslash group reference is replaced literally",
      dictionary.apply("one") == "\\1", repr(dictionary.apply("one")))
check("a named group reference is replaced literally",
      dictionary.apply("two") == "\\g<1>", repr(dictionary.apply("two")))
check("a backslash-n is two characters, not a newline",
      dictionary.apply("three") == "\\n", repr(dictionary.apply("three")))
check("a Windows path is replaced literally",
      dictionary.apply("four") == "C:\\new", repr(dictionary.apply("four")))
check("backslash rules mix with plain rules",
      dictionary.apply("one and two and three and four") == "\\1 and \\g<1> and \\n and C:\\new",
      repr(dictionary.apply("one and two and three and four")))
dictionary.path().write_text("voice pad => VoicePad\n")
dictionary._cache = None
check("a normal rule still substitutes as before",
      dictionary.apply("open voice pad now") == "open VoicePad now",
      repr(dictionary.apply("open voice pad now")))

print("dictionary test passed")
