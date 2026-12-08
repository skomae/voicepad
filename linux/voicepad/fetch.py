"""Fetching a file, with curl as the fallback.

Python's OpenSSL is strict about a CA certificate: one whose basicConstraints is
not marked critical — common on corporate TLS-intercepting proxies — is refused
outright, while curl accepts it. A download behind such a proxy therefore fails
in urllib and succeeds in curl, and the models never arrive.

Rather than turn verification off (VOICEPAD_MODEL_BASE and a local mirror are
the ways to avoid the network entirely), retry the same URL through curl.
"""

import contextlib
import shutil
import subprocess
import urllib.error
import urllib.request
from pathlib import Path
from typing import IO, Callable

USER_AGENT = "VoicePad-Linux"
CHUNK = 1 << 16


def _is_tls_failure(exc: BaseException) -> bool:
    """True for the certificate and handshake errors worth retrying elsewhere.

    A 404, a dead host or a cancelled transfer is not: retrying those through
    curl only delays the same failure.
    """
    text = str(getattr(exc, "reason", exc)).lower()
    return any(word in text for word in ("ssl", "certificate", "handshake", "tls"))


class _Stream:
    """A readable stream of a URL, with the total size when it is known."""

    def __init__(self, url: str):
        self.url = url
        self.total = 0
        self._fh: IO[bytes] | None = None
        self._proc: subprocess.Popen | None = None

    def read(self, size: int = -1) -> bytes:
        assert self._fh is not None, "the stream is not open"
        return self._fh.read(size)

    def close(self):
        if self._proc is not None:
            self._proc.stdout.close()
            if self._proc.poll() is None:
                self._proc.kill()
        elif self._fh is not None:
            self._fh.close()

    def __enter__(self):
        try:
            self._open_urllib()
        except (urllib.error.URLError, OSError) as exc:
            if not _is_tls_failure(exc):
                raise
            self._open_curl(exc)
        return self

    def __exit__(self, *exc_info):
        self.close()

    def _open_urllib(self):
        request = urllib.request.Request(self.url, headers={"User-Agent": USER_AGENT})
        response = urllib.request.urlopen(request, timeout=60)
        # A file:// URL reports its size too; only the curl fallback has none.
        headers = getattr(response, "headers", None)
        self.total = int(headers.get("Content-Length") or 0) if headers else 0
        self._fh = response

    def _open_curl(self, original: BaseException):
        curl = shutil.which("curl")
        if curl is None:
            raise RuntimeError(
                f"{original}\n\nand curl is not installed, so there is no way past it"
            ) from original
        # --fail turns an HTTP error into a non-zero exit instead of an error page,
        # and -- keeps a URL that starts with a dash from becoming an option.
        self._proc = subprocess.Popen(
            [curl, "--fail", "--location", "--silent", "--show-error", "--", self.url],
            stdout=subprocess.PIPE,
        )
        self._fh = self._proc.stdout
        # curl reports the size only when it is done, so this stream has no total
        # and the caller's progress stays indeterminate.


@contextlib.contextmanager
def open_stream(url: str):
    """Opens `url` for reading; see the module docstring for the curl fallback."""
    with _Stream(url) as stream:
        yield stream


def download(url: str, target: Path, progress: Callable[[float], None] = lambda p: None) -> tuple[int, int]:
    """Writes `url` to `target`, reporting progress as a 0..1 fraction.

    Returns the bytes written and the size the server advertised — zero when it
    advertised none, which is what a curl fallback or a file:// URL gives.
    """
    with open_stream(url) as stream:
        done = 0
        with open(target, "wb") as out:
            while True:
                block = stream.read(CHUNK)
                if not block:
                    break
                out.write(block)
                done += len(block)
                if stream.total:
                    progress(min(done / stream.total, 0.999))
    progress(1.0)
    return done, stream.total
