#!/usr/bin/env python3
"""Generate the Homebrew formula for VoicePad's terminal app.

    ./gen-formula.py v0.6.0                 # URL = the GitHub release tag
    ./gen-formula.py v0.6.0 --url file:///tmp/voicepad.tar.gz --sha256 abc…
    ./gen-formula.py v0.6.0 --check         # fail if Formula/voicepad.rb is stale

Resolution is done by `uv pip compile` for each platform Homebrew ships on
(macOS arm64/x86_64, Linux aarch64/x86_64), then each pinned version is mapped
to the exact wheel PyPI would install there, with its own sha256 — Homebrew
formulas install resources offline, and sherpa-onnx/numpy/cffi ship different
binaries per platform. Pure-Python wheels that are byte-identical everywhere
become one top-level resource; the rest are nested in on_macos/on_linux and
on_arm/on_intel blocks.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import subprocess
import sys
import tempfile
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
FORMULA = HERE / "Formula" / "voicepad.rb"

PYTHON_SERIES = "3.13"
PYTHON_MINOR = PYTHON_SERIES.split(".")[1]

# uv's platform names, and the substrings that identify a compatible wheel tag
# for each. Order matters: the first match wins.
PLATFORMS = {
    ("macos", "arm"): "aarch64-apple-darwin",
    ("macos", "intel"): "x86_64-apple-darwin",
    ("linux", "arm"): "aarch64-unknown-linux-gnu",
    ("linux", "intel"): "x86_64-unknown-linux-gnu",
}

ARCH_SUFFIX = {("macos", "arm"): "arm64", ("macos", "intel"): "x86_64",
               ("linux", "arm"): "aarch64", ("linux", "intel"): "x86_64"}

WHEEL = re.compile(r"^.*?-(?P<py>[^-]+)-(?P<abi>[^-]+)-(?P<plat>[^-]+)\.whl$")


def _macos_version(tag: str) -> tuple[int, int]:
    m = re.match(r"macosx_(\d+)_(\d+)_", tag)
    return (int(m.group(1)), int(m.group(2))) if m else (99, 0)


def _glibc(tag: str) -> tuple[int, int]:
    """Lower is more widely compatible: manylinux2014 = 2.17, manylinux_2_28 = 2.28."""
    if tag.startswith("manylinux2014"):
        return (2, 17)
    m = re.search(r"manylinux_(\d+)_(\d+)", tag)
    return (int(m.group(1)), int(m.group(2))) if m else (99, 99)


def _interpreter(py: str) -> int:
    """0 for this Python's own ABI, 1 for an abi3/py3 wheel that also works."""
    if py == f"cp3{PYTHON_MINOR}":
        return 0
    return 1


def candidate_rank(filename: str, os_name: str, arch: str) -> tuple | None:
    """How good a wheel is for this platform, smaller is better; None = unusable."""
    m = WHEEL.match(filename)
    if not m:
        return None
    abi, platforms = m.group("abi"), m.group("plat").split(".")
    if "musllinux" in m.group("plat"):
        return None
    for platform in platforms:
        if platform == "any" and abi == "none":
            return (3, 0, 0, _interpreter(m.group("py")))  # pure Python, but native is better
        if os_name == "macos":
            if not platform.startswith("macosx_"):
                continue
            if platform.endswith("_universal2"):
                family = 2
            elif platform.endswith("_" + ARCH_SUFFIX[(os_name, arch)]):
                family = 1
            else:
                continue
            return (family, *_macos_version(platform), _interpreter(m.group("py")))
        if "manylinux" in platform:
            if not platform.endswith("_" + ARCH_SUFFIX[(os_name, arch)]):
                continue
            return (1, *_glibc(platform), _interpreter(m.group("py")))
    return None


def compile_requirements(python_platform: str, out_dir: Path) -> dict[str, str]:
    """{name: version} from uv, for one platform."""
    target = out_dir / f"{python_platform}.txt"
    subprocess.run(
        ["uv", "pip", "compile", str(HERE / "requirements.in"),
         "--python-version", PYTHON_SERIES, "--python-platform", python_platform,
         "--no-header", "--no-annotate", "--quiet", "-o", str(target)],
        check=True,
    )
    pins = {}
    for line in target.read_text().splitlines():
        line = line.split(";")[0].split("#")[0].strip()
        if not line or line.startswith("-"):
            continue
        m = re.match(r"^([A-Za-z0-9._-]+)==([^\s]+)$", line)
        if m:
            pins[m.group(1).lower().replace("_", "-")] = m.group(2)
    return pins


_pypi_cache: dict[tuple[str, str], dict] = {}


def pypi_files(name: str, version: str) -> list:
    key = (name, version)
    if key not in _pypi_cache:
        url = f"https://pypi.org/pypi/{name}/{version}/json"
        with urllib.request.urlopen(url) as response:
            _pypi_cache[key] = json.loads(response.read(), strict=False)["urls"]
    return _pypi_cache[key]


def pick_wheel(name: str, version: str, os_name: str, arch: str) -> dict:
    ranked = []
    for f in pypi_files(name, version):
        if not f["filename"].endswith(".whl"):
            continue
        rank = candidate_rank(f["filename"], os_name, arch)
        if rank is not None:
            ranked.append((rank, f))
    if not ranked:
        raise SystemExit(f"{name} {version}: no wheel for {os_name}/{arch}")
    return min(ranked, key=lambda pair: pair[0])[1]


def resolve() -> tuple[dict, dict, dict]:
    """Per-platform wheel choices, plus the ones that are identical everywhere."""
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        platform_pins = {}
        for (os_name, arch), uv_platform in PLATFORMS.items():
            platform_pins[(os_name, arch)] = compile_requirements(uv_platform, tmp)
    # macOS-only packages (sounddevice and its cffi) are absent on Linux by
    # design; a name that does resolve somewhere must resolve to one version.
    versions = {}
    for name in set().union(*[set(p) for p in platform_pins.values()]):
        seen = {pins[name] for pins in platform_pins.values() if name in pins}
        if len(seen) > 1:
            raise SystemExit(f"{name}: platforms resolved different versions {seen}")
        versions[name] = seen.pop()
    choices = {}
    for platform, pins in platform_pins.items():
        os_name, arch = platform
        for name in sorted(pins):
            choices[(platform, name)] = pick_wheel(name, versions[name], os_name, arch)
    shared = {}
    for name in versions:
        if any((p, name) not in choices for p in PLATFORMS):
            continue
        wheels = {choices[(p, name)]["filename"] for p in PLATFORMS}
        if len(wheels) != 1:
            continue
        filename = wheels.pop()
        if not filename.endswith("-none-any.whl"):
            continue
        hashes = {choices[(p, name)]["digests"]["sha256"] for p in PLATFORMS}
        if len(hashes) != 1:
            continue
        shared[name] = choices[(("macos", "arm"), name)]
    return choices, shared, versions


VAD_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
VAD_SHA = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"


def resource(name: str, wheel: dict, indent: str) -> str:
    return (f"{indent}resource \"{name}\" do\n"
            f"{indent}  url \"{wheel['url']}\"\n"
            f"{indent}  sha256 \"{wheel['digests']['sha256']}\"\n"
            f"{indent}end\n")


def ruby_name(name: str) -> str:
    return name


def formula(tag: str, version: str, url: str, sha: str, choices, shared, versions) -> str:
    lines = [
        "# Generated by gen-formula.py — do not edit; run the script instead.",
        "class Voicepad < Formula",
        "  include Language::Python::Virtualenv",
        "",
        '  desc "On-device voice notes in any terminal (sherpa-onnx, no cloud)"',
        '  homepage "https://github.com/skomae/voicepad"',
        f'  url "{url}"',
        f'  sha256 "{sha}"',
        f'  version "{version}"',
        "  # The app itself is not open source; the formula is.",
        '  license any_of: ["LicenseRef-Proprietary"]',
        "",
        f'  depends_on "python@{PYTHON_SERIES}"',
        "",
        "  # Wheels PyPI serves identically on every platform Homebrew supports.",
    ]
    for name in sorted(shared):
        lines.append(resource(name, shared[name], "  ").rstrip("\n"))
    # Only the packages that are not byte-identical everywhere: numpy,
    # sherpa-onnx (and its core), and on macOS sounddevice's cffi.
    for os_name in dict.fromkeys(o for o, _ in PLATFORMS):
        per_arch = []
        for arch in (a for o, a in PLATFORMS if o == os_name):
            pins = {name for ((o, a), name) in choices if (o, a) == (os_name, arch)}
            specific = sorted(pins - set(shared))
            if specific:
                per_arch.append((arch, specific))
        if not per_arch:
            continue
        lines.append("")
        lines.append("  on_%s do" % os_name)
        for arch, specific in per_arch:
            lines.append("    on_%s do" % arch)
            for name in specific:
                lines.append(resource(name, choices[((os_name, arch), name)], "      ").rstrip("\n"))
            lines.append("    end")
        lines.append("  end")
    lines += [
        "",
        "  # The Silero VAD both the Flatpak and the Android app bundle.",
        '  resource "silero-vad" do',
        f'    url "{VAD_URL}"',
        f'    sha256 "{VAD_SHA}"',
        "  end",
        "",
        "  def install",
        "    venv = virtualenv_create(libexec, \"python3.13\")",
        "    python = libexec/\"bin/python\"",
        "",
        "    # Homebrew's pip_install wants sdists it can build; every dependency",
        "    # here is a wheel (sherpa-onnx carries prebuilt onnxruntime and is not",
        "    # buildable from source), so install the pinned wheels directly, offline.",
        "    wheels = buildpath/\"wheels\"",
        "    resources.each do |r|",
        '      next if r.name == "silero-vad"',
        "",
        '      r.stage { wheels.install Dir["*.whl"] }',
        "    end",
        "    system python, \"-m\", \"pip\", \"install\", \"--no-deps\", \"--no-index\", \"--no-compile\",",
        "           *Dir[wheels/\"*.whl\"].sort",
        "",
        "    # The app itself is pure Python: build it with the hatchling wheel above.",
        "    system python, \"-m\", \"pip\", \"install\", \"--no-deps\", \"--no-build-isolation\",",
        "           \"--no-compile\", buildpath/\"linux\"",
        "    bin.install_symlink libexec/\"bin/voicepad\"",
        "",
        "    # paths.bundled_vad() looks in sys.prefix/share/voicepad, so the VAD is",
        "    # found without a download on first run.",
        '    resource("silero-vad").stage { (libexec/"share/voicepad").install "silero_vad.onnx" }',
        "  end",
        "",
        "  test do",
        f'    assert_match "{version}", shell_output("#{{bin}}/voicepad --version")',
        "    # The terminal app, the speech engine and the bundled VAD all load.",
        "    system libexec/\"bin/python\", \"-c\", <<~PY",
        "      from voicepad import paths",
        "      import voicepad.tui, voicepad.engine, voicepad.speakers, voicepad.mic",
        "      assert paths.bundled_vad() is not None",
        "    PY",
        "  end",
        "end",
    ]
    return "\n".join(lines) + "\n"


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("tag", help="git tag, e.g. v0.6.0 (its GitHub release tarball is the source)")
    parser.add_argument("--url", help="override the tarball URL (e.g. file:///tmp/voicepad.tar.gz)")
    parser.add_argument("--sha256", help="sha256 of --url (computed for file:// URLs)")
    parser.add_argument("--version", help="formula version (default: the tag without a leading v)")
    parser.add_argument("--check", action="store_true", help="exit 1 if the committed formula differs")
    args = parser.parse_args()

    version = args.version or re.sub(r"^(linux-)?v", "", args.tag)
    url = args.url or f"https://github.com/skomae/voicepad/archive/refs/tags/{args.tag}.tar.gz"
    sha = args.sha256
    if sha is None:
        if url.startswith("file://"):
            sha = sha256_of(Path(url[len("file://"):]))
        else:
            with tempfile.NamedTemporaryFile(suffix=".tar.gz") as tmp:
                urllib.request.urlretrieve(url, tmp.name)
                sha = sha256_of(Path(tmp.name))

    choices, shared, versions = resolve()
    text = formula(args.tag, version, url, sha, choices, shared, versions)

    if args.check:
        if not FORMULA.exists() or FORMULA.read_text() != text:
            print(f"{FORMULA} is stale — run {Path(__file__).name} {args.tag}", file=sys.stderr)
            return 1
        print(f"{FORMULA} is up to date")
        return 0

    FORMULA.parent.mkdir(parents=True, exist_ok=True)
    FORMULA.write_text(text)
    print(f"wrote {FORMULA.relative_to(REPO)}: {len(versions)} packages, "
          f"{len(shared)} platform-independent")
    return 0


if __name__ == "__main__":
    sys.exit(main())
