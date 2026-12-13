# The final pass on the NPU

On phones `NpuGate` allows (today: the Snapdragon SM8850, tested on the OPPO Find N6) the final pass can run Qwen3-ASR on the neural processor. The model code comes from [voicepad-core's `android/engine`](https://github.com/skomae/voicepad-core/tree/main/android/engine); this app decides when to run it and whether to trust the result.

## Measured on the Find N6 (inside the NPU test app, 2026-12-12, battery 31-34 C)

| Note | Whole-note pass |
|---|---|
| 4 s | 0.6-0.7 s |
| 10 s | 1.1-1.25 s |
| 20 s | 2.0-2.4 s |
| 33 s | 3.5-3.9 s |
| 49 s | 5.4-6.0 s |

- Four threads of busy work on the CPU didn't slow it. Not measured beside real live transcription.
- Loading takes 1.1-1.3 s. While loaded it holds about 2.1 GB, twice the model's size.
- Cut into 6-12 s pieces, each took 0.4-1.4 s, but joining them lost text: in a recording that went
  from English to Mandarin, one Mandarin sentence vanished. The whole-note pass kept it there, but
  dropped all the English before a pause in another recording (twice out of two), so `FinalPassCheck.lostLanguage` keeps the live
  text when a language goes missing.

### Started at pauses

On the NPU the pass starts at each pause and redoes the whole note (`EarlyPasses`); more speech
stops it. Clips dictated through the app's own recording (`--es run live`), 3 s auto-split:

| Note | Pass took | Wait at the split |
|---|---|---|
| 7-19 s | 0.7-1.9 s | 0-0.3 s |
| 24 s | 2.3-2.4 s | none |
| 37 s | 3.7-3.8 s | 0.9-1.0 s |
| 53 s (49 s of speech) | 5.6-5.9 s | 2.7-3.3 s; skipped as too long in one run of three |

Pressing Stop right after talking again stops the old pass and runs a new one: 3 s after Stop for
a 24 s note. The live text fell no further behind than with the final pass off (33 s clip).

## NPU test

`./gradlew :app:assembleNputest` builds a separate app (`com.voicepad.app.nputest`) for NPU and Vulkan work, with `NpuTestActivity` in `src/nputest`. Put recordings in its `files/clips`. If a streamed `adb install` hangs (ColorOS over Wi-Fi), `adb push` the APK and run `pm install --user 0 -r` on it.
