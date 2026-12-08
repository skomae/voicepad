"""Telling voices apart: SpeakerEmbedder.kt, SpeakerClustering.kt and
SpeakerTranscript.kt.

Each utterance gets a voice fingerprint (a speaker embedding) from 3D-Speaker's
CAM++ model — the same 28 MB file the Android app downloads once. An utterance
joins the speaker whose running-average fingerprint it resembles, or starts a
new speaker when it resembles none of them. A note with a second voice in it
is written as paragraphs labelled "Speaker 1:", "Speaker 2:"…; a note with
only one voice reads exactly as before.
"""

import urllib.request
from pathlib import Path

import numpy as np

from . import SAMPLE_RATE, models, paths
from .text import join_text

MODEL_URL = (
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/"
    "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"
)
SIZE_MB = 28

#: Shorter speech gives fingerprints too noisy to trust.
MIN_SAMPLES = SAMPLE_RATE

#: Measured with CAM++ on 1–8 s utterances (sherpa-onnx's speaker test
#: recordings, Chinese and English): the same speaker within one recording
#: scored 0.49–0.82, different speakers at most 0.41 (99th percentile; median
#: 0.07). Across different recordings of one person it can drop much lower, so
#: a speaker heard in very different conditions may get a second number rather
#: than be mistaken for someone else.
DEFAULT_THRESHOLD = 0.45
MAX_SPEAKERS = 6
#: Added to the similarity when the utterance is in the language that speaker
#: has been speaking (in a translated conversation, people rarely switch).
LANGUAGE_BONUS = 0.06


def model_path() -> Path:
    return paths.models_dir() / "speaker" / "campplus_zh_en.onnx"


def is_installed() -> bool:
    return model_path().is_file()


def install(progress=lambda p: None):
    """Downloads the voice model once (28 MB) from GitHub Releases."""
    target = model_path()
    if target.is_file():
        progress(1.0)
        return
    target.parent.mkdir(parents=True, exist_ok=True)
    part = target.with_suffix(".part")
    req = urllib.request.Request(models.mirrored(MODEL_URL), headers={"User-Agent": "VoicePad-Linux"})
    total = 0
    with urllib.request.urlopen(req, timeout=60) as resp, open(part, "wb") as out:
        headers = getattr(resp, "headers", None)  # a file:// mirror has none
        total = int(headers.get("Content-Length") or 0) if headers else 0
        done = 0
        while True:
            block = resp.read(1 << 16)
            if not block:
                break
            out.write(block)
            done += len(block)
            if total > 0:
                progress(min(done / total, 0.999))
    if total > 0 and part.stat().st_size != total:
        part.unlink(missing_ok=True)
        raise OSError("Voice model download was incomplete.")
    part.replace(target)
    progress(1.0)


class Embedder:
    """Turns a stretch of speech into a voice fingerprint. Not thread-safe;
    callers serialise access (the session's worker thread does)."""

    def __init__(self, path: Path | None = None):
        import sherpa_onnx

        self._extractor = sherpa_onnx.SpeakerEmbeddingExtractor(
            sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=str(path or model_path()), num_threads=2)
        )

    def embed(self, samples: np.ndarray) -> "np.ndarray | None":
        """The fingerprint of `samples` (16 kHz mono), or None if too short to tell."""
        s = np.ascontiguousarray(samples, dtype=np.float32)
        if s.size < MIN_SAMPLES:
            return None
        # The Python bindings free the stream through the garbage collector;
        # unlike the Android API there is nothing to release.
        stream = self._extractor.create_stream()
        stream.accept_waveform(SAMPLE_RATE, s)
        stream.input_finished()
        if not self._extractor.is_ready(stream):
            return None
        return np.asarray(self._extractor.compute(stream), dtype=np.float32)

    def close(self):
        """Drops the model; the garbage collector frees the native extractor."""
        self._extractor = None


def normalized(v) -> np.ndarray:
    v = np.asarray(v, dtype=np.float32)
    norm = float(np.sqrt(np.dot(v, v)))
    return v.copy() if norm == 0.0 else v / norm


class _Cluster:
    __slots__ = ("id", "centroid", "count", "languages")

    def __init__(self, id: int, centroid: np.ndarray):
        self.id = id
        self.centroid = centroid
        self.count = 0
        self.languages: dict[str, int] = {}

    @property
    def main_language(self) -> str | None:
        return max(self.languages, key=lambda k: self.languages[k]) if self.languages else None


class Clustering:
    """Tells voices apart as a note goes along: each utterance's fingerprint
    joins the most similar speaker heard so far, or starts a new speaker when
    it resembles none of them. Embeddings of short utterances are noisy, so a
    speaker's fingerprint is the running average of their utterances."""

    def __init__(self, threshold: float = DEFAULT_THRESHOLD, max_speakers: int = MAX_SPEAKERS,
                 language_bonus: float = LANGUAGE_BONUS):
        self.threshold = threshold
        self.max_speakers = max_speakers
        self.language_bonus = language_bonus
        self._clusters: list[_Cluster] = []

    @property
    def speaker_count(self) -> int:
        return len(self._clusters)

    def assign(self, embedding, language: str | None = None) -> int:
        e = normalized(embedding)
        best = max(self._clusters, key=lambda c: self._score(c, e, language), default=None)
        if best is not None and (self._score(best, e, language) >= self.threshold
                                 or len(self._clusters) >= self.max_speakers):
            chosen = best
        else:
            chosen = _Cluster(len(self._clusters), e)
            self._clusters.append(chosen)
        # Later utterances count less once a voice is well known, so it can
        # still drift a little (a speaker getting louder, moving away…).
        if chosen.count > 0:
            weight = 1.0 / (min(chosen.count, 20) + 1)
            chosen.centroid = normalized(chosen.centroid * (1 - weight) + e * weight)
        chosen.count += 1
        if language:
            chosen.languages[language] = chosen.languages.get(language, 0) + 1
        return chosen.id

    def reset(self):
        self._clusters.clear()

    def _score(self, cluster: _Cluster, e: np.ndarray, language: str | None) -> float:
        similarity = float(np.dot(cluster.centroid, e))
        main = cluster.main_language
        return similarity + self.language_bonus if language and main and main == language else similarity


class SpeakerTranscript:
    """A note's transcript built utterance by utterance, with the speakers told
    apart by voice: each piece of text comes with its speaker embedding, joins
    a Clustering, and `text` starts a new "Speaker N:" paragraph whenever the
    voice changes.

    A note with only one voice in it reads exactly like an unlabelled note: the
    labels only appear once a second speaker does. A piece with no embedding
    (too short to fingerprint, or the voice model isn't loaded) is taken to be
    the speaker before it."""

    def __init__(self, threshold: float = DEFAULT_THRESHOLD):
        self._voices = Clustering(threshold)
        self._parts: list[tuple[int | None, str]] = []

    def add(self, text: str, embedding=None, language: str | None = None) -> str:
        """Adds `text` spoken by the voice with this embedding; returns the transcript so far."""
        if not text.strip():
            return self.text
        if embedding is not None:
            speaker = self._voices.assign(embedding, language)
        else:
            speaker = self._parts[-1][0] if self._parts else None
        self._parts.append((speaker, text.strip()))
        return self.text

    @property
    def speaker_count(self) -> int:
        return self._voices.speaker_count

    @property
    def text(self) -> str:
        if not self._parts:
            return ""
        # Pieces before the first fingerprint belong to the first voice heard.
        first = next((s for s, _ in self._parts if s is not None), None)
        resolved = [((s if s is not None else first), t) for s, t in self._parts]
        if len({s for s, _ in resolved if s is not None}) <= 1:
            return join_text([t for _, t in resolved])
        paragraphs: list[tuple[int | None, list[str]]] = []
        for speaker, text in resolved:
            if paragraphs and paragraphs[-1][0] == speaker:
                paragraphs[-1][1].append(text)
            else:
                paragraphs.append((speaker, [text]))
        return "\n\n".join(f"{label(s or 0)}: {join_text(parts)}" for s, parts in paragraphs)


def label(speaker: int) -> str:
    return f"Speaker {speaker + 1}"
