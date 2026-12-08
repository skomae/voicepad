"""Speech-to-text engines: SherpaEngine.kt and AutoEngine.kt."""

import os
import re
import sys
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import sherpa_onnx

from . import SAMPLE_RATE, dictionary, guard, models
from .chunks import LONGEST_PAUSES, UTTERANCES


@dataclass
class Transcript:
    text: str
    language: str | None
    engine: str | None = None


def language_from_model(raw: str | None) -> str | None:
    """Normalises what a model reports ("<|zh|>", "zh", "") to a code like "zh", or None."""
    code = (raw or "").strip().removeprefix("<|").removesuffix("|>").lower()
    if 2 <= len(code) <= 3 and code.isalpha() and code not in ("und", "nospeech"):
        return code
    return None


_HAN = re.compile(r"[㐀-䶿一-鿿豈-﫿]")
_KANA = re.compile(r"[぀-ヿ]")


class SherpaEngine:
    """One sherpa-onnx model. Not thread-safe; callers serialise access."""

    def __init__(self, choice: models.EngineChoice, model_dir: Path, language: str = ""):
        self.choice = choice
        # What the model is told to listen for. "" lets it decide; Parakeet has
        # no language parameter and ignores it.
        self.language = language.strip().lower()
        self.grouping = LONGEST_PAUSES if choice.kind == models.WHISPER else UTTERANCES
        files = list(model_dir.iterdir())

        def find(part: str) -> str:
            for f in files:
                if part in f.name and f.name.endswith(".int8.onnx"):
                    return str(f)
            raise FileNotFoundError(f"Model file *{part}*.int8.onnx missing in {model_dir.name}")

        tokens = next((str(f) for f in files if f.name.endswith("tokens.txt")), None)
        if tokens is None:
            raise FileNotFoundError(f"tokens.txt missing in {model_dir.name}")
        threads = max(2, min(4, os.cpu_count() or 2))

        if choice.kind == models.TRANSDUCER:
            self._rec = sherpa_onnx.OfflineRecognizer.from_transducer(
                encoder=find("encoder"), decoder=find("decoder"), joiner=find("joiner"),
                tokens=tokens, num_threads=threads, sample_rate=SAMPLE_RATE, feature_dim=80,
                model_type="nemo_transducer",
            )
        elif choice.kind == models.SENSE_VOICE:
            self._rec = sherpa_onnx.OfflineRecognizer.from_sense_voice(
                model=find(""), tokens=tokens, num_threads=threads, sample_rate=SAMPLE_RATE,
                feature_dim=80, language=self.language or "auto", use_itn=True,
            )
        elif choice.kind == models.WHISPER:
            self._rec = sherpa_onnx.OfflineRecognizer.from_whisper(
                encoder=find("encoder"), decoder=find("decoder"), tokens=tokens,
                num_threads=threads, language=self.language, task="transcribe",
            )
        else:
            raise ValueError("Auto combines two engines; see AutoEngine.")

    def transcribe(self, samples: np.ndarray, language_hint: str | None = None, preview: bool = False) -> Transcript:
        # Very short clips just produce noise or hallucinations.
        if samples.size < SAMPLE_RATE // 2:
            return Transcript("", None)
        stream = self._rec.create_stream()
        stream.accept_waveform(SAMPLE_RATE, samples.astype(np.float32, copy=False))
        self._rec.decode_stream(stream)
        result = stream.result
        raw = result.text.strip()
        # A decoder loop is cut here, before it reaches a note or a pasted word;
        # every engine (Auto included) passes through this one call.
        text = guard.clean(raw, samples.size / SAMPLE_RATE)
        # The user's dictionary has the last word on spelling.
        text = dictionary.apply(text)
        if text != raw:
            print(f"transcript guard: {len(raw)} chars -> {len(text)} for "
                  f"{samples.size // SAMPLE_RATE}s of audio", file=sys.stderr)
        return Transcript(text, language_from_model(getattr(result, "lang", None)), self.choice.short_name)


class AutoEngine:
    """"Auto: Asian + English": SenseVoice decides per utterance whether it is
    Mandarin, Cantonese, Japanese or Korean (keeps its text) or English
    (transcribed again by Parakeet, which is stronger on English)."""

    EAST_ASIAN = {"zh", "yue", "ja", "ko"}
    grouping = UTTERANCES

    def __init__(self, parakeet: SherpaEngine, sense_voice: SherpaEngine):
        self.parakeet, self.sense_voice = parakeet, sense_voice

    def transcribe(self, samples, language_hint=None, preview=False) -> Transcript:
        # The live preview only needs SenseVoice; full routing happens on commit.
        if preview:
            return self.sense_voice.transcribe(samples)
        first = self.sense_voice.transcribe(samples)
        language = language_hint or first.language
        if language in self.EAST_ASIAN:
            return first
        # Only trust Parakeet for explicitly-English, Latin-only text: Parakeet
        # has no Chinese, so Mandarin tagged "en" must stay with SenseVoice.
        if language == "en" and not _HAN.search(first.text) and not _KANA.search(first.text):
            t = self.parakeet.transcribe(samples)
            t.language = "en"
            return t
        return first


def load(choice: models.EngineChoice, language: str = ""):
    if choice.kind == models.AUTO:
        # Auto decides the language per utterance, so its SenseVoice stays on
        # "auto" whatever the default says.
        return AutoEngine(
            SherpaEngine(models.PARAKEET_V3, models.directory(models.PARAKEET_V3), language),
            SherpaEngine(models.SENSE_VOICE_MODEL, models.directory(models.SENSE_VOICE_MODEL)),
        )
    return SherpaEngine(choice, models.directory(choice), language)
