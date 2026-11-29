# Review Instructions (`REVIEW.md`)

## Passes
Run three passes on every diff/PR and tag each finding with its pass:
- **Bugs:** concurrency/mutex deadlocks, native resource leaks (`close()` / `recycle()` missing), OOM hazards on 8 GB devices, broken Compose scroll/state edge cases, wrong vector math or endianness.
- **Security & Privacy:** any network transmission of user files/text/embeddings, PII/OCR text/HF tokens in logs, missing runtime permission checks or SAF persistable URI handling, committed secrets or `.litertlm` binaries.
- **Compliance:** adherence to `intent/spec.md`, `intent/plan.md`, `CLAUDE.md`, `.claude/skills/on-device-ai-ram-policy/SKILL.md`, and `.claude/skills/android-privacy-offline-policy/SKILL.md`.

## What Important means here
Reserve **Important** for findings that could cause OOM crashes (dual-model residency), native memory leaks, privacy/data egress violations, broken search/RAG accuracy, or spec/plan drift. Formatting and minor naming preferences are **Nits**.

## Cap the nits
Report at most five nits per review; summarize the rest as a count.

## Do not report
Generated Room/Hilt/KSP files under `build/` and formatting/lint rules already enforced by `make lint`.
