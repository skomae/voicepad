# VoicePad for Android

Same behaviour as the iOS app: **recording starts the moment the app opens**,
speech is transcribed on-device into a live bubble, and every bubble can be
copied, edited, re-transcribed and rolled back through its revision history.

- **Models** (Settings → Speech → Transcription model), all run on-device through
  [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx):
  - **Auto: Western** (default) — Parakeet TDT v3: English, French, Spanish,
    German and 21 more European languages, switching per sentence.
  - **Auto: Asian + English** — per sentence, SenseVoice decides: Mandarin,
    Cantonese, Japanese and Korean keep SenseVoice's text; English goes to
    Parakeet.
  - Single models: Parakeet v2 (English), SenseVoice, Whisper tiny.en /
    base.en / small.en, Whisper small (multilingual), large-v3 turbo.

  Each downloads once on first use. Recording starts immediately; text
  catches up once the model is ready.
- **First-run offline setup**: the first time the app opens with no models
  downloaded, it offers to pre-download the speech models you want (each
  listed with what it does and its size), so recording works without a
  connection. It also points at the **Model folder** option below, so a
  reinstall can restore the models instead of downloading them again.
- **Where models come from**: speech models, voices and the speaker model
  download from GitHub Releases (k2-fsa/sherpa-onnx), LLM models from
  Hugging Face; translation packs from Google ML Kit. Each downloads once,
  into VoicePad's own storage, which Android deletes on uninstall. **Model
  folder** (Settings): choose a folder (e.g. in Download) and everything
  installed is copied there — speech models, voices (Kitten, MeloTTS), the
  speaker model, LLM files and every ML Kit translation pack (with the
  hashes ML Kit uses to tell a pack is there). A model missing after a
  reinstall is copied back from it instead of downloaded, which also skips
  unpacking the archive on the phone. The folder is synced at launch, so
  packs downloaded later are picked up too. (An access token wouldn't speed
  downloads up: GitHub serves public release files from its CDN the same
  either way.) The other way round works too, for a phone that can't reach
  GitHub: copy a speech model's release `.tar.bz2` into the folder's `models`
  subfolder (Settings → Speech → Model folder, with Advanced on; *Write README* puts the file names
  and links there), and the app unpacks it in place of the download, then copies
  the unpacked model into the folder for next time.
- **Quick model switcher**: tap the model name (top left) to switch between
  models already on the phone, e.g. Auto: Western ↔ Auto: Asian + English.
- **Background voices** (ear button, top bar; also in Settings and the
  switcher): for announcements, a TV or someone across the room. Records
  the room instead of just your voice (raw or camcorder microphone, noise
  suppression off), evens out loudness, and switches to Whisper turbo. In
  testing on distant, echoey speech with background noise, Whisper turbo
  made 10% word errors where Parakeet made 41% (30% vs 65% in heavier
  noise). A speech-enhancement model (GTCRN) was tried and left out: it made
  results worse. Works mid-recording; notes remember the mode so
  re-transcription treats them the same way.
- **Silence trimming and pause-based splitting**: a bundled Silero
  voice-activity detector finds speech. Silence never reaches the model (no
  Whisper hallucinations on quiet stretches, less battery); Parakeet and
  SenseVoice get one call per utterance, and Whisper gets utterances packed
  into ≤25 s chunks split at the **longest pauses**. Committed audio is
  dropped from memory and saved recordings are streamed from disk, so
  recording length is limited only by storage.
- **Live translation**: while you speak, each finished utterance (detected
  at its pause) is translated and the sentence still in progress is
  re-translated as its text updates, so the live bubble shows original,
  pinyin and English side by side. Mixed Mandarin/English recordings read
  as one English text; the finished note keeps that translation.
- **Split** (scissors next to the record button): like a stopwatch lap —
  ends the current note and starts a new one at that instant without
  stopping the microphone, so nothing is lost between them. The finished
  part transcribes in the background while you keep talking.
- **Theme** (Settings): System, Light, Dark or **Pure black (OLED)** —
  true #000000 background, bars and sheets, with cards on near-black so they
  stay readable. Status-bar icons follow the app's theme.
- **Copy when done** (Settings, on by default): whenever a recording finishes
  transcribing — after Stop, a split or an auto-split — it's copied to the
  clipboard with a toast.
- **Type as a Bluetooth keyboard** (keyboard icon, top bar): the phone presents
  itself to a laptop, tablet or another phone as a real Bluetooth keyboard, so a
  note is typed where you are already writing — no cable, no account, no
  copy-paste. The computer does the pairing (*Bluetooth → Add device →
  Keyboard → VoicePad*); the phone-side menu lists paired computers, scans for
  new ones, pairs them, and reconnects the last one you used. Tap a note to type
  it again, or drag the keyboard icon up to pick *Transcription* or the model's
  *Transformed* rewrite; the send sheet shows both versions with a countdown
  (2/3/5/10 s, or 1–30 s) so one glance at the computer decides. *Auto send* can
  type on copy or after the LLM, and a phone as the host is typed at a slower
  pace — an iPhone dropped keys at computer speed. Needs Android 11 or newer and
  a Bluetooth stack with the HID Device profile; Settings explains when this
  phone's firmware doesn't have it, because no app can add it.
  - A boot keyboard only has the keys of a US layout. Accented Latin is folded
    before typing (`é` → `e`, `ß` → `ss`, smart quotes and dashes → ASCII), and
    text with no key at all — Chinese, Japanese, emoji — is never dropped
    silently: the note's romanization is typed when it has one, and otherwise
    the text goes to the clipboard with a sentence saying why nothing appeared.
    A send cut short by a disconnect says how many characters made it and leaves
    the whole text on the clipboard.
- **Small windows** (pop-up / split screen / narrow phones): a compact layout
  with the model as a status dot, title on one line, Background voices and
  Settings in ⋮, a smaller record button, and only Copy under each bubble.
- **Auto-split**: drag up on the scissors (or long-press) to pick a rule —
  after 2 / 3 / 5 / 10 / 30 s of silence, or every 5 / 15 / 30 minutes (at the first
  pause after the interval, or a minute later regardless). Release on an
  option to choose it; drag back to the button to cancel. A badge on the
  scissors shows the active rule. A note with nothing said in it is never
  split off. Tap still splits immediately.
- **Clear recording state**: while recording, the top bar turns red with a
  pulsing REC, elapsed time and part number, the screen gets a red frame,
  and the bar under the button says "Recording — tap ■ to stop". When idle
  it says "Not recording" and the button shows a red dot in a ring.
- **Live notification** while recording: elapsed timer, the latest words
  (expandable), and **Stop** / **Split** buttons; on Android 16 it's also a
  **Live Update** with a "REC" chip in the status bar. After you stop it
  shows "Finishing transcript…" until background transcription is done,
  which also keeps Android from killing that work.
- **Conversation mode** (translate icon, top bar): live two-way translation
  for talking with someone who speaks another language, in **big text**.
  Pick the two languages (any pair ML Kit translates, e.g. English ⇄ 中文);
  each utterance is detected at its pause, assigned to one of the two
  languages (writing system first, then the speech model's tag, then text
  language ID limited to just those two), and translated into the other.
  Speech in progress shows live, translation included.
  - **Layouts**: *Across, top / bottom* (default) splits the screen, the far half
    upside down, each half the whole conversation in one language — lay the
    phone between you; *Across, left / right* (the same split sideways, for a
    wide or unfolded screen with one person at each end); *Side by side*
    (one column per language, both reading the same way, for an
    unfolded or landscape screen); *Transcript* (original, pinyin and
    translation together). Text size adjustable (18–96 sp); the screen
    stays on.
  - **The newest thought owns the stage**: it's big at the bottom of each
    side, lit in its speaker's colour (the glow follows their voice), and
    everything older is small and dim above it — scroll up to read back.
    While words arrive, the newest few are brightest on the speaker's side;
    on the listener's side stand-in characters in *their* script flicker
    where the translation will be and resolve into it when it lands.
  - **Thinking pause** (conversation settings; Off / 3 / 5 / 8 s, default
    5): a turn that stops mid-sentence — no sentence-ending punctuation, an
    ellipsis, or a last word like "and" / 然后 — is held open instead of
    being translated as a fragment. A ring round the microphone drains
    while it's held and refills when the speaker goes on; it's translated
    when the sentence is finished or the time runs out. Finished sentences
    are translated straight away, as before.
  - **Laptop posture and cover screen** (foldables): stand the phone half
    open with the hinge across the screen and the upright half becomes the
    stage while the flat half holds the controls and the conversation so far
    in both languages. If the phone offers its cover screen to apps
    (Android's dual-screen mode), their side is shown there, facing the
    person opposite, and the inside is all yours, with a line saying what
    their screen is showing. Conversation settings say what this phone
    reports, and can turn the cover picture in 90° steps if it comes out
    sideways. Without cover-screen support, both languages share the
    upright half.
  - **One or more microphone channels**: with 1 channel, speakers are told
    apart **by voice** — a 28 MB CAM++ speaker-embedding model (downloaded
    once, on-device) fingerprints each utterance and groups them into
    Speaker 1, 2, 3… (measured on real recordings: same speaker ≥ 0.49
    similarity within a recording, different speakers ≤ 0.41, threshold
    0.45). With 2+ channels — a two-transmitter wireless kit in stereo mode,
    a multi-channel USB interface, or the phone's own two mics — **each
    channel is one speaker** (Mic 1, Mic 2…), each with its own voice
    detector; speech leaking into the other mics is dropped where it's
    quieter. If the channels turn out to carry the same sound (a mono mic
    exposed as stereo), it notices and falls back to telling voices apart.
    Without the voice model, turns are labelled by language.
  - Warns when the current speech model doesn't understand one of the two
    languages and offers the right one (e.g. Auto: Asian for English ⇄
    Mandarin, Parakeet for European pairs, Whisper turbo otherwise).
  - **Open when unfolded** (Settings, or the conversation settings): on a
    foldable, unfolding the phone opens conversation mode and folding it
    goes back to notes.
  - **Layout button** next to the microphone: each tap moves to the next
    layout; its icon shows the current one.
  - **Even Realities G1 glasses** (glasses icon next to the microphone, or
    conversation settings): the conversation also goes to a pair of G1
    smart glasses over Bluetooth LE, so the phone can stay in a pocket. The
    waveguide is a green 640×200 display: **five lines of 40 characters**
    (a Chinese character takes two columns), about 200 characters a page,
    and nothing to scroll. So the glasses get a subtitle track, not a
    transcript: the newest words fill the page from the bottom up and older
    turns scroll off the top. *Them* (default) shows only the other person,
    translated into your language; *Both* shows everything in your
    language, `>` marking their turns and `-` yours. Conversation settings
    preview the exact page, plus the battery and a *Look for the glasses
    again* button.
    Runs on the vendored reverse-engineered
    [Basis protocol](app/src/main/java/com/voicepad/app/glasses/basis/README.md)
    — no Even Realities app needed, though that app must not be connected
    to the glasses meanwhile. See [docs/g1-glasses.md](../docs/g1-glasses.md).
  - **Crash guard**: before each risky native step (several mic channels,
    telling voices apart, the cover screen, on-device voices) VoicePad notes
    it on disk and clears the note afterwards. If the app closed with a note
    left, the next launch says what it was doing and offers to turn that
    off, holding it back until you answer. Crash reports include Android's
    native backtrace where available, with Copy and Share.
  - **Read aloud**: a speaker icon on every turn says it in that half's
    language (tap again to stop); *Read translations aloud* (the speaker
    button next to the microphone, or settings) says each
    translation automatically once its speaker pauses. While the phone is
    talking, the microphone ignores what it hears (its own voice), so the
    reply starts after it. Voices run on the phone: **Kitten** nano v0.8
    (37 MB with its pronunciation dictionary) for English and **MeloTTS**
    (167 MB) for Mandarin, each downloaded the first time it's needed; other
    languages use the phone's own text-to-speech. Kitten skips words missing
    from its dictionary, so numbers, times and prices are spelled out first
    ("3:45pm" → "three forty five pm") and a sentence that still has unknown
    words goes to the phone's voice instead. Both voices were checked by
    transcribing their output back with SenseVoice, which recovered the
    text exactly. Every clip is cached (up to 150 MB), so replays are
    instant. (Piper voices for other languages need a phonemiser that
    sherpa-onnx 2.0 no longer includes, so they aren't offered.)
  - **Keeps listening with the phone locked**: conversation mode runs under a
    foreground service (microphone type), so the app can go to the background
    or the screen can lock and it still hears, translates and updates the
    glasses. A *Conversation* notification stays in the status bar with the
    newest line and **Pause** / **Leave** — private, so a locked screen shows
    nothing until unlocked, and on Android 16 it's a Live Update ("LIVE"
    chip). Pausing or leaving stops it. Note recording is paused while
    conversation mode is open, and resumes after. Each listening stretch is
    saved as a note: its audio plus the speaker-labelled transcript with
    translations.
- **Recordings are never lost to a model failure.** Every note saves its
  transcription status (recording → pending → transcribing → done/failed).
  Audio stays on disk until it has text; failed or waiting recordings show
  *Retry* (and *Retry all*), and are retried automatically when a model
  becomes ready — up to 3 times, so a model that crashes the app can't trap
  it in a loop. The WAV header is checkpointed every ~5 s, so even a recording
  interrupted by a crash or a killed app is repaired and transcribed on the
  next launch.
- **A model that can't keep up asks before stepping down.** Every transcription is
  timed against the speech it covered: three finished turns averaging over 1.5×
  real time put a question on the record bar — *"Can't keep up — switch to
  SenseVoice?"* — naming the lighter model that still understands every language you
  speak, and the switch happens only when you tap **Switch**. The question says what
  saying yes costs: when that model isn't on the phone yet it says so, size included
  (*"It downloads ~165 MB first"*), and the mobile-data question still gates the
  download, so nothing is ever fetched without your OK. Waiting is a real answer —
  the close button puts the question away, it is not asked again for that model, and
  the live text's **N s behind** marker is what shows the lag. When nothing lighter
  still understands what you speak — Parakeet v3 → the English-only v2 for a French
  speaker — there is no question at all: the model is kept rather than quietly
  transcribing the wrong language.
- **Play or share** any recording (share sends the WAV plus its transcript,
  e.g. to Drive or email). Deleting asks for confirmation.
- **Auto-translation to English** (Settings, on by default): the spoken
  language is detected (from the speech model, falling back to ML Kit's text
  language ID) and non-English notes show the English translation next to
  the original — side by side when there's room, stacked on a phone held
  upright — plus **pinyin with tone marks** for Mandarin (with corrections
  for common words ICU reads character-by-character, e.g. 银行 *yín háng*)
  and Latin transliteration for other non-Latin scripts. Translation runs on
  the phone with Google ML Kit; each language's pack (~30 MB) downloads once,
  and is kept in the model folder like the rest when one is chosen.
  Translations are saved per revision, redone when the text is edited,
  retried like transcriptions if they fail, and included in search.
  For Mandarin use SenseVoice or a multilingual Whisper — Parakeet doesn't
  understand Chinese.
- **Microphone choice** (Settings → Microphone): see every connected mic
  (built-in, wired, USB, Bluetooth headset), which one is recording right
  now, and pick one — or leave it on *Automatic*. The choice is remembered;
  if that mic is unplugged the phone's default is used, and recording
  switches back when it reconnects.
- **Archive**: long-press a note → Archive. It leaves the main list (search
  still finds it; ⋮ → Archived notes lists them) and its audio is compressed
  from WAV to AAC (~1.9 → ~0.18 MB a minute). The compressed copy is checked
  for the right length before the WAV is deleted; if anything is off the
  note is left untouched. Archived notes can still be played, shared,
  unarchived and re-transcribed.
- **Export** (⋮ → Export all notes…): saves a ZIP wherever you pick (the
  phone, Drive…) in open formats: `notes.json` with every note — its
  transcript and every earlier version, translation, language, model,
  dates, pinned/archived — and `notes.md`, the same as readable Markdown.
  Optionally the recordings too (`audio/…`, WAV or M4A, linked from both).
  Conversations are exported like any note, with their speaker-labelled
  transcript and translations.
- **Clean up** (⋮ → Clean up…), for notes older than 1, 7 or 30 days or
  any age:
  - **Archive** unpinned notes (hidden, audio compressed);
  - **Compress audio** of every uncompressed recording, pinned ones too,
    keeping them in the list — shows the space before → after;
  - **Delete empty** "No speech detected" notes and their audio (never ones
    still waiting for or retrying transcription);
  - **Delete** unpinned notes.
  Notes being recorded or transcribed are always skipped.
- **Your edits are final**: editing or restoring a note marks it done, a
  transcription that finishes afterwards goes into the history behind your
  edit, and an empty result never replaces text.
- **Dictionaries** (Settings → Speech → Dictionaries): your own words — names, jargon,
  product names — kept in as many dictionaries as you like. Each can be
  turned on or off; open one to add, edit or delete words, or tick words and
  *Move to…* another dictionary. Words in enabled dictionaries are spelled
  your way in every transcript (case fixes like *iphone → iPhone*, split
  words like *chat GPT → ChatGPT*, and one-letter slips on longer words like
  *Kubernetis → Kubernetes*), so translations use them too. None of the
  on-device speech models accepts a word list, so this is applied right
  after recognition; the on-device LLM rewrite is also given the enabled
  words, so it spells them your way instead of "fixing" them. When you save an edit, VoicePad lists the words your
  edit introduced, each with its own checkbox (plus *Check all* / *Uncheck
  all*), and adds the ticked ones to the dictionary you choose.
- **Pin** notes to keep them in a *Pinned* section at the top.
- **Full-text search** across every note — current text, every earlier
  revision and text recovered from unfinished transcriptions. All terms must
  match; `"quoted phrases"` match as written; case and accents are ignored.
  Matches are highlighted.
- Notes are stored as one JSON file per UTC day under `notes/` (`notes/YYYYMMDD.json`,
  each with a `.bak` copy) and audio as 16 kHz WAV files in the app's private
  storage. A `notes.json` from an older version is migrated on first start and
  kept as `notes.json.deprecated`. **Uninstalling the app deletes them** —
  share anything you want to keep first.

## Build

Requires JDK 17+ and the Android SDK (platform 36).

```sh
cd android
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleNext         # "VPNext": a test build that installs beside the real app
./gradlew assembleRelease      # signed with the debug key unless the env vars below are set
./gradlew testDebugUnitTest    # recovery, search, pinning, mic naming, pinyin, translation and conversation tests
```

`assembleNext` builds the same code as **VPNext** (`com.voicepad.app.next`,
debug signed). Its own app id means it installs next to the release-signed
VoicePad on the same phone — a local build can never replace that one, because
the signatures differ, and uninstalling to make room would delete its notes.
Use it for anything you want to try on your own phone. Debug builds also accept
`--es voicepad.demoCaption 'text'` on the launch intent to show the caption view
with that text, for screenshots without speaking. Keep the quotes *inside* the
shell command (`adb shell "am start … --es voicepad.demoCaption 'Two. Sentences.'"`),
or only the first word reaches the app; the seed is dropped the moment real words
arrive, and the caption view headlines only the newest sentence of it.

The sherpa-onnx library (`app/libs/sherpa-onnx-2.0.3.aar`) is downloaded
automatically from GitHub Releases on the first build, and so are voicepad-core's
`voicepad-engine`, `voicepad-models` (model downloads that resume),
`voicepad-recorder` (the microphone: capture, pause and resume, a stalled stream
rebuilt, file splitting, and a notice when another app takes the microphone) and
`voicepad-capability` (which speech model reads which languages, the step down to
a lighter one that never drops a language, the RAM/core tier, and how far behind
the recogniser is) and `voicepad-speechoutput` (the read-aloud player: request
queue, MediaPlayer, WAV clip cache, phone-TTS fallback and voice-download state,
with VoicePad's Kitten/MeloTTS voices and wording plugged in behind its
interfaces). Each is pinned by SHA-256 in `app/build.gradle.kts`.

### Keeping the models

Almost everything the build fetches is too big for git, so each downloaded artifact
is kept in `models/` at the repository root — a gitignored directory shared by
every worktree of this repo:

| path | what it is | size | comes from |
| --- | --- | --- | --- |
| `models/build/sherpa-onnx-2.0.3.aar` | the sherpa-onnx library | 50 MB | GitHub Releases, `k2-fsa/sherpa-onnx` |
| `models/build/silero_vad.onnx` | Silero voice-activity model | 630 KB | same |
| `models/build/zh_dict.dat` | the built Chinese dictionary | 4 MB | built from CC-CEDICT + jieba |
| `models/packs/models/<archive>/` | one speech model, as installed on a phone | 120–640 MB | GitHub Releases, `asr-models` |
| `models/packs/llm/<file>.gguf` | the note LLM, read by llama.cpp | 0.3–2 GB | Hugging Face |
| `models/packs/voices/<name>/` | the voice-identification model | 28 MB | GitHub Releases |

**Keep a copy between builds.** The provisioning tasks in `app/build.gradle.kts`
copy a cached artifact when it is there, download it when it is not, and save
whatever they downloaded back into `models/`, so the next clean build, wiped
`android/app/libs` or extra worktree reuses it instead of pulling the same file from
github.com again. On a China network some of those endpoints are unreachable,
which makes the local copy the only way to build at all. (`git clean -xdf`
deletes it along with every other ignored file; `git clean -df` leaves it
alone.) Nothing in the build requires it: with no `models/` at all the build
takes exactly the old download path, which is what CI does. Put the cache
elsewhere (a mirror, an external disk) with `-PmodelCache=<dir>` or
`VOICEPAD_MODEL_CACHE=<dir>`.

The on-device packs are the bigger prize, and they live on the phone, not in the
build: `scripts/models.sh` saves them into `models/packs/` and copies them back,
in the same layout the app's own **Model folder** uses, so the same directory can
also be picked in Settings → Speech → Model folder and restored without adb.

```sh
# save what a phone already downloaded (needs a debuggable install: VPNext)
scripts/models.sh list                  # what is on the device now
scripts/models.sh save                  # -> models/packs/
scripts/models.sh save <adb-serial>     # when several phones are attached

# put them back after a reinstall, a wipe, or on a second phone
adb shell am force-stop com.voicepad.app.next   # it caches what it finds in memory
scripts/models.sh restore
```

By hand, the same two moves (the release app is not debuggable, so `run-as` only
reads a VPNext install):

```sh
adb exec-out run-as com.voicepad.app.next tar -C files -cf - models llm voices \
  | tar -C models/packs -xf -
adb push models/packs/models/<archive> /data/local/tmp/
adb shell run-as com.voicepad.app.next cp -r /data/local/tmp/<archive> files/models/
```

Each model directory carries its own `.complete` marker, which is what makes the
app treat it as installed; it travels with the directory, so a saved-and-restored
pack needs no download and no unpacking on the phone.

## Releases

`.github/workflows/android-release.yml` builds on every push/PR that touches
`android/`. To publish an APK to **GitHub Releases**, either push a tag:

```sh
git tag v0.2.0 && git push origin v0.2.0
```

or run the **Android** workflow from the Actions tab and enter a version.

### Signing (one-time setup)

Without signing secrets the release APK uses a throwaway debug key, which
installs fine but can't be updated in place by a later build. To sign
properly, create a keystore once and keep it safe — losing it means users
must uninstall to update:

```sh
keytool -genkeypair -v -keystore voicepad-release.jks -alias voicepad \
  -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 voicepad-release.jks   # macOS: base64 -i voicepad-release.jks
```

Then add these repository secrets (Settings → Secrets and variables → Actions):

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | the base64 output above |
| `ANDROID_KEYSTORE_PASSWORD` | keystore password |
| `ANDROID_KEY_ALIAS` | `voicepad` |
| `ANDROID_KEY_PASSWORD` | key password |
