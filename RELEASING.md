# Release process

Two branches, two versions of the app:

| Branch | What it is | App id | Signing |
|--------|-----------|--------|---------|
| `main` | the stable release — tagged `vX.Y.Z`, published to GitHub Releases | `com.voicepad.app` | release key (CI secrets) |
| `dev`  | the stable dev version — every VPNext test build comes from here | `com.voicepad.app.next` | debug key |

VPNext installs *beside* the release app. Never uninstall `com.voicepad.app` —
it holds the user's notes.

## Day to day

1. All work branches off `dev`: `git switch -c feat/thing origin/dev`.
2. PRs target `dev`; CI builds and tests them.
3. Merge to `dev` when green. `dev` stays buildable — it is the VPNext source.
4. `main` receives merges from `dev` only, at release time. No direct commits.

## VPNext test builds

From `dev` (or a worktree based on it):

```sh
cd android
JAVA_HOME=$HOME/jdks/jdk-21.0.13.1+2/Contents/Home \
  VOICEPAD_VERSION_CODE=<n> ./gradlew assembleNext
```

`<n>` must be above the highest VPNext versionCode installed on any target
device — check each one with
`adb shell dumpsys package com.voicepad.app.next | grep versionCode`; devices
drift. Builds are named by this number ("VPNext 404").

## Cutting a release

1. When `dev` is stable, open a PR `dev` → `main` and merge it.
2. From `main`, dispatch:

   ```sh
   gh workflow run android-release.yml --ref main -f version=X.Y.Z
   ```

   CI runs the tests, builds the release APK, verifies its signing certificate,
   and publishes GitHub Release `vX.Y.Z` with `VoicePad-X.Y.Z.apk`.
3. On phones: `adb install -r` the APK — same release key as the installed
   app, so it updates in place. If anything looks off, compare
   `apksigner verify --print-certs` against the installed certificate.

## Hotfixes

Branch off `main`, PR into `main`, release, then merge `main` back into `dev`
so the branches never diverge.
