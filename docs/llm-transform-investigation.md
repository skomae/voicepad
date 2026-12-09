# On-device transform: what to change (investigation notes)

Tested overnight against the app's real prompt (system + worked example + `<transcript>` tags),
6 messy transcripts (English + Mandarin), greedy sampling, via LM Studio on the Mac
(same weights the phone runs; quality transfers, on-device speed not measured).

## What's actually wrong (reproduced)

Two bugs dominate, and they're prompt-level, not model-level:

1. **Mandarin gets translated to English.** The instruction says "Keep the language", but the
   baseline model still turned `这个功能还可以但是就是有点慢...` into `This function works but...`.
   This is the one you'll notice most, since you dictate Mandarin.
2. **Example echo.** When a transcript means roughly the same thing as the worked example
   ("I think we should go now"), the model spits the example back instead of editing. The app
   already detects this (`isExampleEcho`) and retries without the example, so it's masked in
   production but costs a second request and sometimes degrades the retry.

Filler/stutter removal is otherwise decent across the board.

## Recommendation 1 — add a language guard to the prompt (zero download, biggest win)

Append one sentence to the instruction in `LlmPrompt.kt`:

    Reply in the same language as the transcript: if the transcript is Mandarin, reply in
    Mandarin, never translate.

Evidence (LFM2.5-1.2B, the current model):

- `这个 功能 还 可以 但是 就是 有 点 慢...`
  - before: `This function works but it is slow and the results sometimes don't work.`  (translated)
  - after:  `这个功能还可以，但是就是有点慢，然后那个结果有时候不对。`            (stayed Mandarin)
- `嗯 那个 我觉得 我们 应该 现在 就 走 了 吧 你 知道`
  - before: `So I think we should go now.`  (echo)
  - after:  `所以我们应该现在就走。`          (clean, stayed Mandarin)

This is the single cheapest, most certain improvement. Do it regardless of anything else.

## Recommendation 2 — swap Qwen2.5-0.5B for Qwen3-0.6B (drop-in, ~484 MB)

The current "Qwen 0.5B" entry is Qwen2.5, which is two generations old. Qwen3-0.6B is its
modern replacement: Apache 2.0, 100+ languages, strong instruction following, and it had the
cleanest Mandarin filler removal of anything I tested:

- `这个 功能 还 可以 但是 就是 有 点 慢 然后 那个 结果 有 时候 不对`
  - Qwen3-0.6B: `这个功能还可以，但是有点慢，结果有时候不对。`  (best — dropped 就是/那个/有时候)
  - LFM2.5-1.2B: translated to English
  - Qwen3.5-2B: kept the fillers

GGUF: `https://huggingface.co/Qwen/Qwen3-0.6B-GGUF` — Q4_K_M is ~484 MB (same class as the
current 469 MB). Adding it is a new `LlmChoice` entry.

One caveat: Qwen3 defaults to thinking mode. The app's `LlmChoice.noThinking` flag exists
precisely for this — set `noThinking = true` on the entry and verify the JNI's no-think path
covers Qwen3's thinking tokens (it should; that's what the flag was built for).

## Recommendation 3 (only if you want a real quality step) — a bigger model

If the 0.6B/1.2B class still isn't good enough, the next rung that stayed faithful in my tests:

- **Qwen3.5-2B** (MLX tested, `qwen3.5-2b`): best language fidelity — kept Mandarin even
  without the guard, and fixed English stutters cleanly. Needs a GGUF republished for the app
  (the GGUF repo was less certain than Qwen3's).
- **SmolLM3-3B** (`ggml-org/SmolLM3-3B-GGUF`, Q4_K_M ~1.8 GB): fully open, strong instruction
  following (IFEval 76.7), but 3B is a real download vs the current 731 MB.

Both are "more lift" (bigger download), which is why they're third.

## What I'd skip for now

- **Ternary models (BitNet b1.58 / TriLM).** llama.cpp added ternary quants (tq1_0/tq2_0),
  but there are open eval bugs (ggml-org/llama.cpp #12997 shows BitNet still failing to load),
  the app's vendored llama.cpp would need upgrading to a version with ternary support, and
  these are efficiency/research models — unproven for an edit-only rewrite. High lift, uncertain
  win. Park it.
- **Smaller Liquid models (LFM2.5-230M / 350M).** You're already on Liquid's best small
  instructor (LFM2.5-1.2B). The smaller ones are tuned for tool-calling/data-extraction, not
  careful text editing. `LFM2.5-1.2B-Thinking` exists (reasoning under 1 GB) but thinking mode
  means slower replies on the phone for little gain on this task.

## Bottom line

Do 1 (one line, verified win) and 2 (drop-in modern model) — both are low-lift. Re-evaluate;
only reach for a 2B-3B model if those two together still aren't enough.
