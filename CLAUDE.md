# PocketRAG (`com.pocketrag.app`)

Offline Android multimodal semantic search & local RAG Q&A powered by Google AI Edge LiteRT-LM (`EmbeddingGemma 2` + `Gemma 4 E2B`).

## Commands
- **Build:** `make build` (`./gradlew assembleDebug` — healthy output ends with `BUILD SUCCESSFUL`)
- **Test:** `make test` (`./gradlew testDebugUnitTest` — healthy output: all tests green, 0 failed)
- **Lint:** `make lint` (`./gradlew lintDebug` — healthy output: 0 lint errors)
- **All checks:** `make check` (runs build, test, and lint)

## Conventions
- Kotlin + Coroutines/Flow, MVVM + Clean Architecture, Hilt DI, Jetpack Compose (Material 3).
- All LiteRT-LM engine initialization, embedding, and generation **must** run off the main thread (`Dispatchers.Default` / `Dispatchers.IO`).
- Every native LiteRT-LM resource (`EmbeddingEngine`, `Engine`, `Conversation`) and `Bitmap` / `PdfRenderer` must be closed or recycled deterministically (`use` / `finally`).
- Never bundle `.litertlm` model weights in `assets/`; store them only in `context.filesDir/models/`.
- Zero network egress of user content (photos, OCR text, PDFs, queries, embeddings). Network is strictly limited to user-initiated model downloads.

## Architecture
- `ai/` — `ModelManager` (Mutex RAM orchestrator), `MultimodalEmbedder`, `RagQaService`, `ModelDownloadManager`, `CitationParser`.
- `data/` — Room DB (`IndexedItemEntity`, DAO, `FloatArray <-> ByteArray` converters), DataStore `PreferencesRepository`, `VectorStoreRepository`.
- `domain/` — `VectorMath` (Matryoshka truncation + L2 normalization + dot product) and domain models.
- `ingestion/` — `DocumentAndMediaExtractor` (MediaStore + SAF PDF/TXT), `OcrProcessor` (ML Kit), `TextChunker`.
- `worker/` — `IndexingWorker` (`HiltWorker`), `IndexingScheduler`, `IndexingProgressRepository`.
- `ui/` — Compose M3 `theme/`, `navigation/`, `search/`, `rag/`, `settings/`.
- `intent/` — Committed SDLC audit trail (`intent.md`, `spec.md`, `plan.md`).

## Things to avoid
- **Never** hold `EmbeddingEngine` and `Gemma 4 E2B` `Engine` in RAM simultaneously (8 GB device target). Always acquire engines through `ModelManager`.
- **Never** nest a vertically scrollable grid inside a vertically scrollable `LazyColumn`; use `StaggeredGridItemSpan.FullLine` in a single `LazyVerticalStaggeredGrid`.
- **Never** log user file contents, OCR text, prompts, or Hugging Face tokens.
- Keep `intent/plan.md` updated in the same commit if implementation departs from the plan.

## Verifying your work
Run `make check` before reporting any task complete and include the literal command output. If a test fails, fix the implementation, not the test.
