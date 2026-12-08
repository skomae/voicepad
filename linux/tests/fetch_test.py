"""Downloads fall back to curl when Python's TLS refuses the certificate.

    python linux/tests/fetch_test.py
"""

import ssl
import subprocess
import sys
import tempfile
import urllib.error
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "linux"))

from voicepad import fetch  # noqa: E402


def check(name: str, ok: bool, detail: str = ""):
    print(("ok   " if ok else "FAIL ") + name + (f"  — {detail}" if detail else ""))
    if not ok:
        sys.exit(1)


BODY = b"the archive bytes, more or less" * 500

with tempfile.TemporaryDirectory() as tmp:
    tmp = Path(tmp)
    source = tmp / "thing.bin"
    source.write_bytes(BODY)
    url = f"file://{source}"

    # The ordinary path: urllib, with a size to report.
    with fetch.open_stream(url) as stream:
        check("urllib reads the file", stream.read() == BODY)
        check("a file:// URL still reports a size", stream.total == len(BODY), str(stream.total))

    written, total = fetch.download(url, tmp / "copy.bin", lambda p: None)
    check("download writes the bytes", (tmp / "copy.bin").read_bytes() == BODY)
    check("download reports what it wrote", (written, total) == (len(BODY), len(BODY)), f"{written}, {total}")

    # A certificate Python refuses: the same URL through curl instead.
    original = fetch._Stream._open_urllib

    def refuse(self):
        raise urllib.error.URLError(
            ssl.SSLCertVerificationError(
                "[SSL: CERTIFICATE_VERIFY_FAILED] certificate verify failed: "
                "Basic Constraints of CA cert not marked critical"))

    fetch._Stream._open_urllib = refuse
    try:
        with fetch.open_stream(url) as stream:
            check("the TLS failure falls back to curl", stream.read() == BODY)
        written, total = fetch.download(url, tmp / "curl.bin")
        check("download falls back to curl too",
              (tmp / "curl.bin").read_bytes() == BODY and total == 0, f"{written} bytes")
    finally:
        fetch._Stream._open_urllib = original

    # Not a certificate problem: retrying through curl would only delay it.
    try:
        with fetch.open_stream("http://127.0.0.1:1/nothing"):
            pass
    except urllib.error.URLError as exc:
        check("a dead host is not retried", "ssl" not in str(exc.reason).lower(), str(exc.reason)[:60])
    else:
        check("a dead host is not retried", False, "no error raised")

    # A 404 is an HTTP error, not a TLS one.
    try:
        fetch.download("http://127.0.0.1:1/nothing", tmp / "never.bin")
    except urllib.error.URLError:
        check("a failed download leaves no file", not (tmp / "never.bin").exists())
    else:
        check("a failed download leaves no file", False, "no error raised")

    # No curl and no way past the certificate: say so rather than hang.
    which = fetch.shutil.which
    fetch.shutil.which = lambda name: None
    fetch._Stream._open_urllib = refuse
    try:
        with fetch.open_stream(url):
            pass
    except RuntimeError as exc:
        check("without curl the reason is explained", "curl is not installed" in str(exc))
    else:
        check("without curl the reason is explained", False, "no error raised")
    finally:
        fetch.shutil.which = which
        fetch._Stream._open_urllib = original

    # curl really is what runs, and it really is given the URL as an argument.
    seen = {}
    real_popen = subprocess.Popen

    def spy(argv, **kwargs):
        seen["argv"] = argv
        return real_popen(argv, **kwargs)

    fetch.subprocess.Popen = spy
    fetch._Stream._open_urllib = refuse
    try:
        with fetch.open_stream(url):
            pass
    finally:
        fetch.subprocess.Popen = real_popen
        fetch._Stream._open_urllib = original
    check("curl gets --fail and the URL",
          "--fail" in seen.get("argv", []) and url in seen["argv"], " ".join(seen.get("argv", [])))

print("fetch test passed")
