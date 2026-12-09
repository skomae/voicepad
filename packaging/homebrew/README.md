# Packaging the terminal app

Two files, one generator:

| | |
| --- | --- |
| `requirements.in` | what the terminal app needs (numpy, sherpa-onnx, textual, sounddevice on macOS, hatchling to build) |
| `gen-formula.py` | resolves that set per platform, pins every wheel sha256, writes `Formula/voicepad.rb` |
| `release.sh` | regenerates for a tag and publishes it to the tap |

The tap is [`skomae/homebrew-voicepad`](https://github.com/skomae/homebrew-voicepad);
it holds the generated formula and nothing else, so `brew install
skomae/voicepad/voicepad` needs no `brew tap` first.

## Never edit the formula

```bash
python3 gen-formula.py v0.2.0                  # the GitHub archive of a tag
python3 gen-formula.py v0.2.0 --url file:///tmp/voicepad-0.2.0.tar.gz   # a test build
python3 gen-formula.py v0.2.0 --check          # fail if the committed formula is stale
```

It runs `uv pip compile` once per platform Homebrew supports (macOS arm64 and
Intel, Linux aarch64 and x86_64), so a dependency that only exists on one of
them lands in an `on_macos`/`on_linux` + `on_arm`/`on_intel` block and the rest
become one top-level resource. Changing `requirements.in` and re-running it is
the whole procedure for adding a dependency.

## Releasing

```bash
./release.sh --tag v0.2.0 --dry-run   # show what changes
./release.sh --tag v0.2.0             # regenerate, verify, push the tap
./release.sh --commit 1a2b3c4         # a ref that is not a tag yet
```

It refuses to write a formula whose tarball does not fetch (a `404` URL in the
tap is worse than no formula), and a `--tag` whose `VERSION` in
`linux/voicepad/__init__.py` disagrees with the tag name. Prefer tags: the tap
installs a GitHub archive, and a branch commit's archive stops resolving once
its pull request is squash-merged and the branch deleted.

## What the formula does

Homebrew's `venv.pip_install` hands sdists to pip with `--no-binary=:all:`, and
sherpa-onnx cannot be built from source — it ships prebuilt onnxruntime. So the
formula stages every pinned wheel and installs them directly, offline, then
builds `linux/` with the hatchling wheel that is already in the venv. The Silero
VAD is staged into the venv's `share/voicepad/`, where `paths.bundled_vad()`
looks, so there is no first-run download.
