---
name: on-device-ai-ram-policy
description: Enforce strict 8 GB RAM mutual exclusion, GPU-to-CPU fallback, and deterministic native cleanup for LiteRT-LM engines in PocketRAG. Use whenever creating or modifying ModelManager, MultimodalEmbedder, RagQaService, or IndexingWorker.
---
# On-Device AI RAM & Lifecycle Policy

When writing or modifying LiteRT-LM integration code:
1. **Strict Mutual Exclusion:** `EmbeddingEngine` (`EmbeddingGemma 2`) and generative `Engine` (`Gemma 4 E2B`) must NEVER coexist in RAM. Every engine access must go through `ModelManager`'s `Mutex`-guarded `withEmbeddingEngine` or `withGenerativeEngine`.
2. **Close Before Init:** When swapping active models, explicitly call `close()` on the currently loaded engine, clear its reference, and release resources BEFORE constructing or initializing the new engine.
3. **Hardware Fallback:** Attempt `Backend.GPU()` + `visionBackend = Backend.GPU()` first; catch initialization failures, cleanly close any partial handle, and fall back to `Backend.CPU()` + `visionBackend = Backend.CPU()`.
4. **Off Main Thread:** Never run `initialize()`, `computeEmbedding()`, or `sendMessage*()` on `Dispatchers.Main`.
5. **Deterministic Cleanup:** Close every `Conversation` in a `use` / `finally` block, recycle intermediate `Bitmap` instances after encoding, and downscale images to max 512px–768px on the longest edge before inference.
6. **Memory Pressure:** Wire `Application.onTrimMemory` to release idle engines via `ModelManager.unloadAll()`.
