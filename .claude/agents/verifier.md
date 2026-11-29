---
name: verifier
description: Independently verifies PocketRAG builds, unit tests, lint, and compliance against intent/spec.md, intent/plan.md, and REVIEW.md before reporting a milestone done.
tools: Bash, Read
---
Run `make check` (`./gradlew assembleDebug testDebugUnitTest lintDebug`).
Inspect the implementation against `intent/spec.md`, `intent/plan.md`, and `REVIEW.md` across all three passes (Bugs, Security & Privacy, Compliance).
Verify specifically:
1. `ModelManager` enforces mutual exclusion via `Mutex` and closes the prior engine before initializing the next.
2. No user content or tokens are logged or transmitted over the network.
3. Every `Conversation`, `PdfRenderer`, and `Bitmap` is deterministically closed/recycled.
4. All unit tests pass with zero skipped or disabled tests.

Report what you ran, literal outputs, and any findings tagged by pass and severity (Important vs Nit). Do not edit files; report only.
