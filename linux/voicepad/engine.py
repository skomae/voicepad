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


FINAL_PASS_ENGINE = "Qwen3-ASR 0.6B"   # what a FINAL_PASS revision says it came from

#: The model writes its answer as `<|zh|><asr_text>…`; the marker carries the
#: language and the tag is not part of the note.
_MARKER = re.compile(r"^\s*<\|([A-Za-z]{2,3})\|>\s*")
_ASR_TAG = re.compile(r"<\|?asr_text\|?>", re.IGNORECASE)


def split_language(raw: str, reported: str | None = None) -> tuple[str | None, str]:
    """(language code or None, text) from a Qwen3-ASR answer."""
    text = raw or ""
    language = language_from_model(reported)
    marker = _MARKER.match(text)
    if marker:
        language = language or language_from_model(marker.group(1))
        text = text[marker.end():]
    return language, _ASR_TAG.sub("", text).strip()


def final_pass_threads(cores: int | None = None) -> int:
    """Threads for the Qwen3 final pass: 1 on small machines (<= 4 cores),
    else 2 — the measured sweet spot, never more (four is slower)."""
    count = cores if cores is not None else (os.cpu_count() or 1)
    return 1 if count <= 4 else 2


class Qwen3FinalPass:
    """Qwen3-ASR 0.6B: one finished note, transcribed again for accuracy.

    Not a live engine — it is slower and reads one clip whole. Two threads is
    the measured sweet spot on desktop CPUs (one thread on <= 4 cores; four is
    slower), and the KV cache is given a longer total length than the 512
    default: at 512 the model drops the tail of anything past ~15 s of audio
    and returns half a sentence.
    """

    def __init__(self, model_dir: Path | None = None, num_threads: int | None = None,
                 max_new_tokens: int = 512):
        folder = Path(model_dir) if model_dir else models.final_pass_dir()
        if num_threads is None:
            num_threads = final_pass_threads()
        self.num_threads = num_threads
        self._rec = sherpa_onnx.OfflineRecognizer.from_qwen3_asr(
            conv_frontend=str(folder / "conv_frontend.onnx"),
            encoder=str(folder / "encoder.int8.onnx"),
            decoder=str(folder / "decoder.int8.onnx"),
            tokenizer=str(folder / "tokenizer"),
            num_threads=num_threads,
            sample_rate=SAMPLE_RATE,
            max_new_tokens=max_new_tokens,
            max_total_len=2048,
        )

    def transcribe(self, samples: np.ndarray) -> Transcript:
        if samples.size < SAMPLE_RATE // 4:
            return Transcript("", None, FINAL_PASS_ENGINE)
        stream = self._rec.create_stream()
        stream.accept_waveform(SAMPLE_RATE, np.asarray(samples, dtype=np.float32))
        self._rec.decode_stream(stream)
        result = stream.result
        language, text = split_language(getattr(result, "text", ""), getattr(result, "lang", None))
        # The same decoder-loop guard every engine passes through.
        text = guard.clean(text, samples.size / SAMPLE_RATE)
        text = dictionary.apply(text)
        return Transcript(text, language, FINAL_PASS_ENGINE)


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
