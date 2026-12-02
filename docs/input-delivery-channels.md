# Input delivery: how VoicePad's text reaches a text field

VoicePad's core feature is: **speak → on-device transcription → (optional LLM rewrite)
→ the text lands in whichever field has focus**, hands-free. The transcription and
rewrite are the same engine everywhere; what changes is *how the text gets delivered*.
This document records the delivery channels, their tradeoffs, and why Shizuku is the
right one for the floating-widget case on Android.

## The four channels

### 1. IME (a real keyboard)

A third-party `InputMethodService` selected as the system keyboard. This is the only
mechanism that natively writes into the focused field with full cursor, selection and
composing control — `inputConnection.commitText()` goes straight into the field.

- Pros: reliable, zero latency, no extra permission beyond selecting the keyboard,
  works in every text field, cursor-aware editing, composing underlines.
- Cons: it *replaces* the user's keyboard (Gboard is gone while it's active), and it
  only exists while a text field is focused. Heavy adoption friction: a keyboard can
  read every keystroke.

### 2. HID (Bluetooth keyboard emulation) — already shipped

VoicePad presents itself as a Bluetooth HID keyboard and types into a *paired computer*
(or phone, or tablet). This is the `transmit/` package (`BluetoothKeyboardSink`,
`KeyboardSend`, `TypingPlan`).

- Pros: device-level, below every app sandbox, so it reaches **any** device — an
  Android phone can type into an iPhone, iPad, Mac, or Windows box. This is VoicePad's
  cross-device story.
- Cons: blind (types into whatever has focus, no app/cursor awareness), requires
  Bluetooth pairing and a second device, and it only reaches *other* devices, not the
  phone's own fields.

### 3. Accessibility service

An `AccessibilityService` can find the focused node and set/paste text from a floating
overlay.

- Pros: no pairing, types into other apps on the same device.
- Cons: requires the accessibility permission (a trust wall), only works where apps
  expose accessibility nodes, and is less dependable than an IME for real editing.

### 4. Shizuku (shell-level input injection) — the floating-widget channel

Shizuku is an app that briefly receives ADB/shell privileges and shares them with other
apps over binder. With it, VoicePad calls the hidden `IInputManager.injectInputEvent`
with shell identity — the same thing `adb shell input` uses — and can therefore inject
keystrokes into **this device's** focused field from a floating overlay, no root, no
IME, no Bluetooth.

- Pros: the exact "Mac widget" superpower (global synthetic input on the same device),
  keeps the normal keyboard, floats anywhere, works offline, no pairing, lower and more
  predictable latency than HID.
- Cons: one-time ADB/wireless-debugging setup (re-authorizes after every reboot),
  shell is effectively root-lite (a trust consideration), and the injection is "blind"
  paste — same no-app-awareness as HID. Requires Android 11+ for wireless-debugging
  auto-start.

## Why Shizuku for the floating widget

The floating widget's job — always-listening mic, captions, then "type into the field
I'm looking at" — is exactly the global-text-injection case that Android forbids for
normal apps and that a Mac/Windows desktop app gets for free (`CGEvent`/`SendInput`).
Of the three Android-approved ways around that (IME, HID, accessibility), Shizuku is the
only one that delivers the desktop-widget feel:

- it does not replace the keyboard (IME does),
- it types into the phone's own fields, not a second device (HID types *out*),
- it needs no accessibility trust screen.

The cost is the ADB setup step, which fits this project's audience (sideload + ADB
already). HID remains the cross-device channel to iPhones and Macs; the IME remains an
option if precise in-field editing ever matters more than the floating form factor.

## iPhone reality

An iOS keyboard extension **cannot access the microphone**, even with full access, and
cannot launch the main app to record in the background. So a true "dictation keyboard"
is not buildable on iOS by anyone. VoicePad's iPhone story is the HID channel: the
Android phone (or the G1 glasses) pairs with the iPhone as a Bluetooth keyboard and
types into whatever field the iPhone has focused. A native iOS app can only do
"dictate → copy → paste".

## Implementation (Shizuku)

- `app/src/main/java/com/voicepad/app/shizuku/ShizukuInput.kt` — the injector. `status()`
  reports `READY` / `NO_PERMISSION` / `NOT_RUNNING`; `typeText()` puts the transcript on
  the clipboard and injects `KEYCODE_PASTE` (down + up) through
  `IInputManager.injectInputEvent` wrapped in `ShizukuBinderWrapper`. Reflection on
  `android.hardware.input.IInputManager$Stub` avoids compiling against the hidden AIDL.
- The clipboard route is deliberate: `input text` mangles non-ASCII (CJK), while the
  clipboard carries the full string and `KEYCODE_PASTE` inserts it as-is — the same
  approach scrcpy and similar tools use.
- Wiring: `VoicePadApplication` calls `ShizukuInput.init(this)`; `RecordingController`
  exposes `shizukuTyping` + `shizukuStatus` in `UiState`, `setShizukuTyping`,
  `refreshShizuku`, and `requestShizukuPermission`; `copyWhenDone` injects the paste when
  the toggle is on and Shizuku is `READY`. Settings shows the toggle, the live status,
  and a "Grant Shizuku permission" button.
- Dependencies: `dev.rikka.shizuku:api:13.1.5` and `dev.rikka.shizuku:provider:13.1.5`,
  plus the `rikka.shizuku.ShizukuProvider` entry in `AndroidManifest.xml`.

### User setup (once per boot)

1. Install the Shizuku app (shizuku.rikka.app/download).
2. Start it — on Android 11+ via wireless debugging, no PC needed; otherwise
   `adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh`.
3. In VoicePad → Settings → "Type into this device", flip "Shizuku typing" on and tap
   "Grant Shizuku permission" when prompted.

## Caveats

- The injection is a **paste into whatever has focus**: VoicePad must be floating above
  (split-screen/freeform) or running in the background while another app's field has
  focus, otherwise the paste lands nowhere useful.
- The target field must accept paste; password fields and some web inputs won't.
- Shizuku stops on reboot and must be restarted (wireless-debugging auto-start helps).
- The clipboard is left holding the transcript (consistent with the existing
  copy-to-clipboard behaviour), so a second manual paste is still possible.
