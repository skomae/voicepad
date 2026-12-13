# Backport to Android: to-do

Features and fixes that the iOS/Mac apps and the `universal` fork have and Android doesn't.
Surveyed 2026-12-07. Android is otherwise ahead of both, and pinned notes are at parity.
None of the three has reminders, to-dos, calendar or agent features: that work is new, not a backport.

## How to pick an item up

1. **Start from fresh `main`.** Always `git pull` first, then branch, e.g. `git switch -c backport/version-code`.
2. **Read the source, then write it again in Kotlin.**
   - `universal` (`~/projects/universal`) is a public fork of this repo: copying its Kotlin over is fine.
     See a change with `git -C ~/projects/universal show <commit>`. Bring the fork up to date with
     `git -C ~/projects/universal fetch upstream` if needed.
   - **The iOS/Mac apps are in a private repo.** Read it to learn the behaviour, but never copy
     its code, comments or strings into this repo. Write the Android version from the behaviour.
3. **Build and test Android** with JDK 21 (the default JDK 27 breaks Gradle):
   `cd android && JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew testDebugUnitTest`
   All unit tests should pass; if one fails on a fresh `main`, pull again before assuming it's yours.
4. **Tick the box here** in the same PR, and add the PR link.

Effort: S = under a day, M = a few days, L = a week or more.

---

## From the universal fork

### [x] 1. versionCode that only goes up — S, **bug, do first**
- **Closed, not ported (2026-12-07):** not a bug here. Tags and CI builds share one `run_number` counter that
  only goes up (installed phones: v0.2.1 = 157, ci.167 = 167). Universal's scheme would put tagged releases
  (v0.5.0 = 5000) above every CI build and stop CI builds installing over them.
- **Problem:** `.github/workflows/android-release.yml:56` sets `VOICEPAD_VERSION_CODE` from
  `github.run_number`, which isn't guaranteed to rise. A lower versionCode means the update won't install.
- **Source:** universal commit `6a2daf68` ("derive versionCode from the version (monotonic)"),
  same workflow file.
- **Android target:** `.github/workflows/android-release.yml`. `android/app/build.gradle.kts:179` reads the
  variable and needs no change.
- **Done when:** a CI build's versionCode comes from the version and is higher than the current
  release's (installed phones are at 157 and 167).

### [x] 2. Phone-strength tiers and dropping to a lighter model after a crash — M
- **Done (2026-12-07):** `transcription/CapabilityTier.kt`, Lite mode switch in Settings, heavy models marked,
  `HEAVY_ASR` crash guard on large speech models, crash dialog offers a lighter speech model or a smaller LLM.
  **Left:** universal's speed check (real-time factor) that switches to Lite by itself, and Lite mode doesn't
  yet steer `EngineChoice.recommendedFor` or conversation mode's model choice.
- **What:** check RAM, cores and ABI, plus a short speed test. Hide heavy models on weak ("Lite") phones.
  After a crash or low-memory kill during heavy work, offer a lighter model.
- **Source:** universal commit `60ca7e03`:
  `android/app/src/main/java/com/voicepad/app/transcription/CapabilityTier.kt` and its `CrashGuard.kt` changes.
- **Android target:** `transcription/`, `CrashGuard.kt`. Merge with `llm/DeviceSpecs.kt` and `llm/LlmGuidance.kt`,
  which already cover the LLM side, so there's one tier for both speech and LLM models.
- **Why now:** on-device agent tasks (detecting to-dos and events) will be the heaviest thing the app runs.

### [x] 3. Install a model from a `.tar.bz2` dropped in the model folder — S–M
- **Done (2026-12-07)** for speech models (README generated from `EngineChoice`; files stay flattened).
  Files go in the folder's `models/` subfolder.
  **Left:** the same for voices (`speech/LocalVoices.kt`), and listing what the folder holds in Settings.
- **Source:** universal commit `5cb7f98c`: `transcription/TarBz2.kt`, `ModelArchivePaths.kt`,
  `ModelReadme.kt`, `ModelFolder.kt`. It also writes a README of file names and checksums into the folder.
- **Android target:** `transcription/ModelManager.kt` (expects files already unpacked today).
- **Why:** installing models without network or GitHub access.

### [x] 4. Conversation mode: cut at the quietest point when the language changes — M
- **Done (2026-12-07)** for the fixed language pair: `LanguageCut.kt`, `SwitchRecut.kt`, `ConfusableLanguages.kt`.
  Only runs when the letters make the switch certain. **Left:** universal's merge fallback, and its replay test
  harness (commit `09798749`).
- **Source:** universal `conversation/LanguageCut.kt`, `SwitchRecut.kt`, `ConfusableLanguages.kt`.
  Close neighbours (Spanish/Portuguese) keep their own label instead of flipping.
- **Android target:** `conversation/` (`ConversationLanguages.kt` and the controller).

### [ ] 5. Long-press a conversation turn to fix its language or pin the pair — S
- **Source:** universal commit `e171fab8`.
- **Android target:** `ui/ConversationScreen.kt`, `ui/ConversationStage.kt`.

### [ ] 6. Pinyin over each character instead of over the line — S
- **Source:** universal `conversation/PinyinRuby.kt`.
- **Android target:** `PinyinLine` in `ui/Bubbles.kt` and the conversation bubbles.

### [ ] 7. Themed (monochrome) launcher icon — S
- **Source:** universal commit `5f7dd72a`, `res/mipmap-anydpi-v26/`. Take the monochrome layer only,
  not the universal branding.

### [ ] 8. Offline zh⇄en translation (Bergamot), falling back to ML Kit — L
- **Source:** universal `transcription/BergamotModels.kt`, `TranslationEngine.kt`, `EnglishTranslator.kt`
  (includes a crash fix).
- **Android target:** the translation path in `transcription/EnglishTranslator.kt` (which universal also changed), `RecordingController.kt` and `data/TranslationJoin.kt`.
- **Why:** translation on phones without Google services.

### [ ] 9. (Optional) Release build with the model bundled — S
- **Source:** universal commit `3d3ae36b`, `-PbundleModel` in `build.gradle.kts`.
  Only as an extra build variant, never the default.

Not needed: the fork's `ui/HistoryScreen.kt` (conversations are already saved as notes here), the
Cyrillic-means-Russian bug (not shared; see `ConversationLanguages.kt:95`), and the European-language
mangling (already fixed by #89).

---

## From iOS/Mac (private: rewrite from behaviour, never copy)

### [ ] 10. Saved-prompt library — S, **do before agent tasks**
- **Behaviour:** save and delete prompts explicitly, browse them, and pull a note's text into the instruction
  editor. Also the base for agent-task templates ("turn into a to-do", "make a calendar event").
- **Read:** the iOS/Mac LLM service and settings screens (search the private repo's history for "saved prompts").
- **Android target:** `recentPrompts` in `RecordingController.kt` (~lines 293, 433, 2826) is auto-remembered
  only. Add saved prompts next to it, plus a picker in the settings sheet and the keyboard prompt menu.

### [x] 11. Downloads that respect metered data — S–M
- **Done (2026-12-07):** `MobileDataGate` (voicepad-models); asks with the size on mobile data, or waits for Wi-Fi;
  setting under Transcription model. **Left:** the final-pass model (`FinalPass.kt`) and voices don't go through
  the gate yet; no automatic fetch of a missing conversation language model.
- **Behaviour:** start downloads on Wi-Fi; on mobile data, ask first and show the size. Fetch a missing
  conversation-mode language model automatically.
- **Read:** the iOS app's connection monitoring and model download planning.
- **Android target:** `transcription/ModelManager.kt`, `llm/LlmModelManager.kt` (no connection check today;
  use `ConnectivityManager.isActiveNetworkMetered`).

### [x] 12. Edit while still dictating (voice cursor) — M
- **Done (2026-12-07):** `data/VoiceCursorBuffer.kt` + tests, `ui/LiveEditSheet.kt`; tap the live words to open it.
  Save, Save & send (copies even with copy-when-done off) or Cancel; the note is held and never auto-sent,
  other notes finishing meanwhile are sent after it closes, and it never splits while open. **Left:** the same
  tap in the keyboard tab and the tabletop layout.
- **Behaviour:** type corrections while recording; new speech goes in at a "voice cursor"; nothing is
  copied or sent until you say so.
- **Read:** the iOS live-edit sheet and the Mac live editor (search for "voice cursor").
- **Android target:** live text in `RecordingController.kt` and `LiveBubble` in `ui/Bubbles.kt`. The buffer
  logic should be a plain class with unit tests.
- **Why:** also the natural place to review a detected reminder or event before saving it.

### [ ] 13. Fix a paste — M
- **Behaviour:** remember where a note was sent, and re-send the corrected text there after an edit.
- **Read:** the Mac app's auto-paste (same change as the saved prompts).
- **Android target:** Shizuku and Bluetooth-keyboard sends (`transmit/`, `typeNote` in `RecordingController.kt`).

### [x] 14. Time dividers in the note list — S
- **Done (2026-12-07):** `data/NoteTime.kt` + `NoteTimeTest`, shown in the main list.
- **Behaviour:** chat-style dividers ("12 min later", then day and time), with none inside a quick burst of notes.
- **Read:** the iOS note-time grouping.
- **Android target:** the main `LazyColumn` in `ui/VoicePadScreen.kt`. Today each bubble shows a relative time
  (`ui/Bubbles.kt` ~662). Put the grouping rule in `data/` with tests.

### [x] 15. First-run walkthrough — S
- **Done (2026-12-07):** `ui/SetupSheet.kt` is now 3 steps (permissions, model, translation and downloads);
  the permission step moves on by itself once both are allowed.
- **Behaviour:** permissions, model, translation packs; nothing is recorded until setup is finished.
- **Read:** the iOS and Mac onboarding views.
- **Android target:** `ui/SetupSheet.kt` (partial today).

For reference only: an MLX benchmark on iPhone measured it 1.1–1.3x faster than llama.cpp. Android stays on llama.cpp.

---

## Suggested order
Remaining: 10 (prompt library) → 5, 6, 7 (small) → 13 → 8, 9.
