#!/bin/sh
# Save VoicePad's on-device model packs off a phone, and push them back.
#
# The speech models (120-640 MB each), the note LLM (0.3-2 GB) and the voice
# model (28 MB) are downloaded by the app into its private storage, so a
# reinstall, a wipe or a second phone pays for every one of them again — from
# github.com and huggingface.co, which some networks (China) can't reach at all.
# This keeps a copy in the gitignored models/packs/, in the layout of the app's
# own model folder, so the same directory can also be picked in
# Settings -> Models and restored without adb at all.
#
#   scripts/models.sh list    [serial] [package]
#   scripts/models.sh save    [serial] [package]
#   scripts/models.sh restore [serial] [package]
#
# Only a debuggable install can be read this way, which is why the default
# package is the VPNext test build (com.voicepad.app.next). Override with
# VOICEPAD_PKG or the third argument. Restore stops the app first: it keeps
# what it finds in memory, and a running copy would rewrite the folders.
set -eu

root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
packs="${VOICEPAD_MODEL_CACHE:-$root/models}/packs"
pkg="${VOICEPAD_PKG:-com.voicepad.app.next}"
adb="${ADB:-adb}"

usage() {
    sed -n '2,19p' "$0" | sed 's/^# \{0,1\}//'
    exit 2
}

cmd="${1:-}"
[ -n "$cmd" ] || usage
shift || true
serial="${1:-}"
[ $# -gt 0 ] && shift
[ $# -gt 0 ] && pkg="$1"
[ -n "$serial" ] || serial="${ANDROID_SERIAL:-}"

adb_() {
    if [ -n "$serial" ]; then "$adb" -s "$serial" "$@"; else "$adb" "$@"; fi
}

# `adb install` state must be a booted device, not "offline"/"unauthorized".
check() {
    adb_ get-state >/dev/null 2>&1 || {
        echo "no device (try: adb devices)" >&2
        exit 1
    }
}

stop_app() {
    adb_ shell am force-stop "$pkg" >/dev/null 2>&1 || true
}

do_list() {
    check
    echo "$pkg on $(adb_ get-serialno 2>/dev/null || echo device):"
    adb_ shell "run-as $pkg sh -c 'cd files && du -sh models/* llm/* voices/* 2>/dev/null'" || true
}

# Files the app keeps, by path inside files/: models/<archive>/ (a speech model
# plus its .complete marker), llm/<name>.gguf + <name>.gguf.complete,
# voices/<name>/ (the speaker-identification model).
FOLDERS="models llm voices"

do_save() {
    check
    stop_app
    tmp=$(mktemp -d "${TMPDIR:-/tmp}/voicepad-models.XXXXXX")
    trap 'rm -rf "$tmp"' EXIT INT TERM

    present=$(adb_ shell "run-as $pkg sh -c 'cd files && ls -d $FOLDERS 2>/dev/null'" | tr -d '\r')
    if [ -z "$present" ]; then
        echo "no model folders in $pkg on this device" >&2
        exit 1
    fi
    # One tar out of the app's private dir: run-as reads it as the app's uid.
    # shellcheck disable=SC2086
    adb_ exec-out run-as "$pkg" tar -C files -cf - $present > "$tmp/packs.tar"
    tar -C "$tmp" -xf "$tmp/packs.tar"

    for folder in $FOLDERS; do
        [ -d "$tmp/$folder" ] || continue
        mkdir -p "$packs/$folder"
        for entry in "$tmp/$folder"/*; do
            [ -e "$entry" ] || continue
            name=$(basename "$entry")
            rm -rf "$packs/$folder/$name"
            cp -R "$entry" "$packs/$folder/$name"
            echo "saved $folder/$name"
        done
    done
    du -sh "$packs"
}

do_restore() {
    check
    [ -d "$packs" ] || { echo "nothing saved in $packs yet (run: scripts/models.sh save)" >&2; exit 1; }
    stop_app
    adb_ shell "run-as $pkg mkdir -p files/models files/llm files/voices"

    for folder in $FOLDERS; do
        [ -d "$packs/$folder" ] || continue
        for entry in "$packs/$folder"/*; do
            [ -e "$entry" ] || continue
            name=$(basename "$entry")
            adb_ shell rm -rf /data/local/tmp/voicepad-model
            adb_ push "$entry" /data/local/tmp/voicepad-model >/dev/null
            # Same filesystem, so the copy is instant; -r keeps the .complete marker.
            adb_ shell "run-as $pkg rm -rf 'files/$folder/$name'"
            adb_ shell "run-as $pkg cp -r /data/local/tmp/voicepad-model 'files/$folder/$name'"
            adb_ shell rm -rf /data/local/tmp/voicepad-model
            echo "restored $folder/$name"
        done
    done
    echo "start the app; Settings -> Models shows them installed"
}

case "$cmd" in
    list) do_list ;;
    save) do_save ;;
    restore) do_restore ;;
    -h | --help | help) usage ;;
    *) usage ;;
esac
