"""The model download honours a mirror (VOICEPAD_MODEL_BASE).

A network can block the release host while github.com works, so the archives can
come from an http folder or a file:// copy on the local disk instead:

    VOICEPAD_MODEL_BASE=file:///Users/you/models voicepad --feed memo.wav

    python linux/tests/models_test.py
"""

import io
import os
import sys
import tarfile
import tempfile
from contextlib import contextmanager
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad import models, paths, speakers  # noqa: E402

ARCHIVE = "sherpa-onnx-whisper-tiny.en"


def check(name: str, ok: bool, detail: str = ""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail else ""))
    if not ok:
        sys.exit(1)


@contextmanager
def base(value):
    """VOICEPAD_MODEL_BASE for the body of the block (None leaves it unset)."""
    old = os.environ.get("VOICEPAD_MODEL_BASE")
    if value is None:
        os.environ.pop("VOICEPAD_MODEL_BASE", None)
    else:
        os.environ["VOICEPAD_MODEL_BASE"] = value
    try:
        yield
    finally:
        if old is None:
            os.environ.pop("VOICEPAD_MODEL_BASE", None)
        else:
            os.environ["VOICEPAD_MODEL_BASE"] = old


# The default is the GitHub release, untouched.
with base(None):
    check("no override means the GitHub release",
          models.download_base() == models.DEFAULT_BASE
          and models.PARAKEET_V3.download_url ==
          f"{models.DEFAULT_BASE}/{models.PARAKEET_V3.archive}.tar.bz2")

# A mirror replaces the whole prefix; a trailing slash or spaces do not double up.
with base("http://tower:8000/models"):
    check("a mirror replaces the prefix", models.download_base() == "http://tower:8000/models")
    check("the archive name follows the mirror",
          models.PARAKEET_V3.download_url ==
          "http://tower:8000/models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2")
with base("http://tower:8000/models/"):
    check("a trailing slash is fine", models.download_base() == "http://tower:8000/models")
with base("   "):
    check("blank means the default", models.download_base() == models.DEFAULT_BASE)


def make_archive(directory: Path, archive: str) -> Path:
    """A .tar.bz2 shaped like a real one: a folder holding the weights, the
    tokens, and files the installer must not keep."""
    target = directory / f"{archive}.tar.bz2"
    with tarfile.open(target, "w:bz2") as tar:
        for name, body in ((f"{archive}/model.int8.onnx", b"weights"),
                           (f"{archive}/tokens.txt", b"a b c\n"),
                           (f"{archive}/README.md", b"not wanted"),
                           (f"{archive}/config.cfg", b"not wanted")):
            info = tarfile.TarInfo(name)
            info.size = len(body)
            tar.addfile(info, io.BytesIO(body))
    return target


with tempfile.TemporaryDirectory() as tmp:
    tmp = Path(tmp)
    mirror = tmp / "mirror"
    mirror.mkdir()
    make_archive(mirror, ARCHIVE)

    with base(f"file://{mirror}"):
        os.environ["XDG_DATA_HOME"] = str(tmp / "data")
        choice = models.BY_KEY["WHISPER_TINY_EN"]
        check("the mirror URL is a file URL",
              choice.download_url == f"file://{mirror}/{ARCHIVE}.tar.bz2", choice.download_url)

        models.install(choice, lambda progress: None)
        installed = models.directory(choice)
        check("the archive installed from the mirror", (installed / ".complete").exists())
        check("only the weights and tokens are kept",
              sorted(p.name for p in installed.iterdir()) ==
              [".complete", "model.int8.onnx", "tokens.txt"],
              str(sorted(p.name for p in installed.iterdir())))
        check("a second install sees it as installed", models.is_installed(choice))

        # The VAD and the speaker model live under other release folders, so a
        # mirror serves them flat, by file name.
        with base(f"file://{mirror}"):
            check("the VAD URL is mirrored by name",
                  models.mirrored(paths.VAD_URL) == f"file://{mirror}/silero_vad.onnx",
                  models.mirrored(paths.VAD_URL))
            check("the speaker model URL is mirrored by name",
                  models.mirrored(speakers.MODEL_URL).endswith(
                      "/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"),
                  models.mirrored(speakers.MODEL_URL))
        with base(None):
            check("no mirror leaves the release URLs alone",
                  models.mirrored(paths.VAD_URL) == paths.VAD_URL
                  and models.mirrored(speakers.MODEL_URL) == speakers.MODEL_URL)

        # The VAD comes from the same place when a mirror is set.
        (mirror / "silero_vad.onnx").write_bytes(b"vad")
        original = paths.bundled_vad
        paths.bundled_vad = lambda: None
        try:
            vad = models.ensure_vad()
        finally:
            paths.bundled_vad = original
        check("the VAD downloads from the mirror too",
              vad.read_bytes() == b"vad" and str(vad).startswith(str(tmp / "data")), str(vad))

print("models test passed")
