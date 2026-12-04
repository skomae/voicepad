#!/usr/bin/env bash
# Builds the VoicePad Flatpak, installs it for this user, and writes a
# single-file bundle (voicepad.flatpak) that installs on any other machine.
#
#   ./build.sh            build + install + bundle
#   ./build.sh --bundle   build + bundle only
set -euo pipefail
cd "$(dirname "$0")"

APP=cc.x0t.VoicePad
OUT=${OUT:-build}
mkdir -p "$OUT"

# The GNOME 51 runtime and SDK, per user so no sudo is needed (the runtime
# itself is usually already installed system-wide on Fedora Atomic / Bluefin).
# Only touch the network when they are actually missing: Bluefin already has
# Flathub, and re-adding it here fails on networks that redirect
# dl.flathub.org in a loop.
if ! flatpak info org.gnome.Platform//51 >/dev/null 2>&1 || \
   ! flatpak info org.gnome.Sdk//51 >/dev/null 2>&1; then
    flatpak remote-add --user --if-not-exists flathub https://dl.flathub.org/repo/flathub.flatpakrepo
    for ref in org.gnome.Platform//51 org.gnome.Sdk//51; do
        flatpak info "$ref" >/dev/null 2>&1 || flatpak install --user --noninteractive flathub "$ref"
    done
fi

find voicepad -name __pycache__ -prune -exec rm -rf {} +
# OSTree refuses to write once the disk is 97% full (3% of a 1 TB disk is
# 30 GB); a fixed 1 GB floor lets the ~110 MB build through on a full disk.
if [[ ! -d "$OUT/repo" ]]; then
    ostree init --repo="$OUT/repo" --mode=archive-z2
    ostree config --repo="$OUT/repo" set core.min-free-space-size 1GB
fi
flatpak-builder --user --force-clean --state-dir="$OUT/state" --repo="$OUT/repo" "$OUT/app" "$APP.yml"
flatpak build-bundle --runtime-repo=https://dl.flathub.org/repo/flathub.flatpakrepo \
    "$OUT/repo" "$OUT/voicepad.flatpak" "$APP"
echo "Bundle: $OUT/voicepad.flatpak"

if [[ "${1:-}" != "--bundle" ]]; then
    flatpak install --user --noninteractive --reinstall "$OUT/voicepad.flatpak"
    echo "Installed. Open VoicePad from the app grid, or: flatpak run $APP"
fi
