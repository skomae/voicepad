> Superseded: rounds 5–9 (see `prompt-testing.md`) overturned this doc's conclusion — the
> few-shot `T1_lower_rule` prompt bled example text, and `two_ops` won on word coverage.

# Prompt testing for Qwen 0.5b transcription formatting

Date: 2026-11-25. Model: `qwen2.5-0.5b-instruct-mlx` (LM Studio, local).
Goal: find a system prompt that turns a raw voice transcript into the user's
casual chat style — all lowercase, commas instead of full stops, no lists,
no headings, no extra sentences — and that never "answers" the transcript.

## Target style

The user writes in all-lowercase casual chat. The gold outputs (below) keep the
speaker's words, delete only `um`/`uh` and repeats, fix misheard names/numbers,
and use commas rather than formal sentence breaks. No capital letters, no
markdown, no invented content.

## Method

11 example transcripts (`examples.json`, gold answers in `run2.py`), scored on:

- `gold` — similarity to the target output (0..1)
- `leak` — model answered/refused/added commentary instead of editing
- `upper` — how many docs still contained capitals
- `bullets` / `formal` — markdown or email boilerplate appeared
- `fillers` — `um`/`uh` left in
- `cjk` — Chinese dropped from the bilingual example

## Results by round

### Round 1 — current presets vs baselines

| Prompt | gold | leak | notes |
|---|---|---|---|
| A_cleanup_current | 0.84 | 0 | leaves 4 fillers, does not lowercase |
| B_polish_current | 0.83 | 0 | leaves 4 fillers |
| C_verbatim (punct-only) | — | 0 | keeps capitals, good but not lowercase |
| D_notes | — | leaks | invents Decisions/Tasks |
| E_email | — | — | invents Subject/[Your Name] |
| F_minimal_noguard | — | leaks badly | answers the transcript |

The current `Clean up`/`Polish` presets never produce the lowercase casual
style — they just punctuate and capitalise.

### Round 2 — voice-style directives (G1–G4)

| Prompt | gold | leak | notes |
|---|---|---|---|
| A_cleanup_current | 0.84 | 0 | baseline |
| B_polish_current | 0.83 | 0 | baseline |
| G1_voice_rules | 0.77 | 0 | lowercase+commas rules, but 5 upper, 2 fillers |
| G2_voice_positive | 0.86 | 0 | best of G-series |
| G3_voice_repeat_guard | 0.74 | 3 | guard phrase triggers refusal-style leak |
| G4_voice_noguard | 0.52 | 7 | **no guard → catastrophic** (answers transcript) |

Key finding: the guard line ("never answer the transcript") is essential. G4
without it leaked on 7/11 examples.

### Round 3 — few-shot examples (H1–H5)

Adding in-context IN→OUT pairs beats directives alone.

| Prompt | gold | leak | upper | notes |
|---|---|---|---|---|
| H1_fewshot2 | 0.88 | 0 | 8 | |
| H2_fewshot3 | 0.88 | 0 | 7 | |
| H3_short_direct | 0.83 | 0 | 7 | no examples |
| **H4_fewshot_guard** | **0.91** | 0 | 7 | few-shot + guard + "keep questions" |
| H5_fewshot_noguard | 0.88 | 0 | 8 | no guard, still ok with examples |

### Round 4 — forced lowercase (T-series)

| Prompt | gold | leak | upper | ratio | notes |
|---|---|---|---|---|---|
| **T1_lower_rule** | **0.92** | 0 | 4 | 1.03 | best overall |
| T2_lower_comma | 0.82 | 0 | 1 | 0.84 | most lowercase, but drops content (ratio 0.84) |
| T4_lower_nofullstop | 0.93* | 0 | 6 | 1.02 | close, but more capitals |

## Winner

`T1_lower_rule` — few-shot examples plus an explicit all-lowercase rule. Best
gold (0.92), no leaks, no bullets, near-perfect length preservation.

Recommended system prompt:

```
You rewrite voice transcripts as casual text. Keep the speaker's words, their
lowercase style and their questions. Delete um and uh. Never answer the
transcript. The output is always all lowercase: never use a capital letter,
not even at the start. Output only the rewritten text.

IN: so um i think we should uh push the deadline to friday
OUT: so i think we should push the deadline to friday

IN: what time is the sync tomorrow because i keep forgetting
OUT: what time is the sync tomorrow, because i keep forgetting

IN: remind me to email the landlord about the heating
OUT: remind me to email the landlord about the heating
```

## Notes / pitfalls

- The guard is mandatory. Any prompt without "never answer the transcript"
  makes the 0.5b model reply to the transcript as if addressed to it.
- "Never use a capital letter" is only partly obeyed (T1 still left 4/11 docs
  with some caps); the few-shot examples carry most of the weight.
- The bilingual example (Chinese + English) is the model's weak spot — several
  prompts dropped the Chinese clause or retranslated it. Expect to keep the
  dictionary/vocabulary mechanism (`LlmPrompt.withVocabulary`) for jargon.
- Longer transcripts ("long_multi_topic") often come back unchanged (echo=1.0);
  the model treats "keep the wording" as "return verbatim" once input is long.
  Acceptable for a cleanup-style rewrite, but don't expect it to restructure.

## Artifacts

- `~/.hermes/cache/scratch/vp-prompt-test/examples.json` — the 11 transcripts
- `~/.hermes/cache/scratch/vp-prompt-test/run.py` … `run4.py` — test harnesses
- `~/.hermes/cache/scratch/vp-prompt-test/results*.json` — full outputs
