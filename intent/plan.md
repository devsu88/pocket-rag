# Implementation Plan: PocketRAG (from intent/intent.md & intent/spec.md)

- **Date:** 2026-11-29
- **Status:** Approved (2026-11-29 — proceeding to Build)

## Order of Work & Files That Change

### Step 1: Project Setup, Gradle, Hilt, Room DB & DataStore Preferences
- **Build & Wrapper:**
  - `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, `gradle/wrapper/*`, `gradlew`, `Makefile`
  - `app/build.gradle.kts`, `app/proguard-rules.pro`
  - `app/src/main/AndroidManifest.xml` (`android:largeHeap="true"`, `libvndksupport.so`, `libOpenCL.so`, media/network permissions, Hilt WorkManager provider override)
- **Verify LiteRT-LM 0.20.0 API:**
  - Verified `com.google.ai.edge.litertlm:litertlm-android:0.20.0` exact class/method signatures (`EmbeddingEngine`, `EmbeddingEngineConfig`, `EmbeddingOptions`, `EmbeddingResponse`, `InputData`, `Engine`, `EngineConfig`, `Conversation`, `ConversationConfig`, `Contents`, `Content`, `Backend`, `SamplerConfig`, `LogSeverity`) via `javap` before writing wrappers.
- **Core App & DI:**
  - `app/src/main/java/com/pocketrag/app/PocketRagApplication.kt` (`@HiltAndroidApp`, `Configuration.Provider` for `HiltWorkerFactory`, `onTrimMemory` hook calling `ModelManager.unloadAll()`)
  - `app/src/main/java/com/pocketrag/app/di/DatabaseModule.kt`
  - `app/src/main/java/com/pocketrag/app/di/DataStoreModule.kt`
  - `app/src/main/java/com/pocketrag/app/di/AiModule.kt`
- **Persistence & Preferences:**
  - `app/src/main/java/com/pocketrag/app/domain/model/EmbeddingDimension.kt`
  - `app/src/main/java/com/pocketrag/app/data/local/entity/MediaType.kt`
  - `app/src/main/java/com/pocketrag/app/data/local/entity/IndexedItemEntity.kt`
  - `app/src/main/java/com/pocketrag/app/data/local/converter/VectorConverters.kt` (`FloatArray <-> ByteArray` via little-endian `ByteBuffer`)
  - `app/src/main/java/com/pocketrag/app/data/local/dao/IndexedItemDao.kt`
  - `app/src/main/java/com/pocketrag/app/data/local/PocketRagDatabase.kt`
  - `app/src/main/java/com/pocketrag/app/data/preferences/UserPreferences.kt` & `PreferencesRepository.kt` (Matryoshka dimension 128/256/512, enabled MediaStore buckets, SAF tree URIs, charging-only toggle, auto-OCR toggle, optional HF token)
  - `app/src/main/java/com/pocketrag/app/domain/math/VectorMath.kt` (Matryoshka truncation, L2 normalization, dot product)
  - `app/src/main/java/com/pocketrag/app/data/repository/VectorStoreRepository.kt` (`searchTopK`, pruning, stats, DB size)

### Step 2: `ModelManager` (RAM Orchestration) & `MultimodalEmbedder`
- `app/src/main/java/com/pocketrag/app/ai/ModelSpec.kt` (registry for `EmbeddingGemma 2` & `Gemma 4 E2B`, file paths, expected sizes, download URLs, `ModelStorageLocation`, shared folder constants `Downloads/LiteRT-LM`)
- `app/src/main/java/com/pocketrag/app/ai/SharedModelResolver.kt` (pure, unit-tested resolver prioritizing `Downloads/LiteRT-LM` with canonical + case-insensitive alias matching before app-private fallback)
- `app/src/main/java/com/pocketrag/app/ai/LiteRtEngineHandles.kt` (testable LiteRT-LM 0.20.0 engine abstractions & factory)
- `app/src/main/java/com/pocketrag/app/ai/ModelDownloadManager.kt` (direct 1x-space streaming to `Downloads/LiteRT-LM` via `MediaStore.Downloads` `IS_PENDING = 1` + HTTP Range resume or direct `.part` staging in `sideload`, zero post-download copy, SAF `.litertlm` import, one-tap move private -> shared with storage pre-check, SHA-256 / integrity check, deletion)
- `app/src/main/java/com/pocketrag/app/ai/ModelManager.kt` (`Mutex`-guarded mutual exclusion: closes Embedder before loading Generator and vice versa; GPU -> CPU automatic fallback; deterministic `close()`)
- `app/src/main/java/com/pocketrag/app/ai/MultimodalEmbedder.kt` (asymmetric prompt formatting, image downscaling <= 512px, Matryoshka truncation + L2 normalization via `VectorMath`)

### Step 3: `DocumentAndMediaExtractor` & `IndexingWorker`
- `app/src/main/java/com/pocketrag/app/ingestion/TextChunker.kt` (400–500 token semantic chunking with 10–15% overlap preserving page numbers)
- `app/src/main/java/com/pocketrag/app/ingestion/OcrProcessor.kt` (Google ML Kit Text Recognition wrapper with deterministic bitmap recycling)
- `app/src/main/java/com/pocketrag/app/ingestion/DocumentAndMediaExtractor.kt` (`MediaStore` image scanning & bucket discovery + SAF PDF/TXT extraction + OCR on screenshots/receipts)
- `app/src/main/java/com/pocketrag/app/worker/IndexingProgressRepository.kt` (`StateFlow<IndexingProgress>` synchronized with WorkManager progress)
- `app/src/main/java/com/pocketrag/app/worker/IndexingNotificationManager.kt` (Progress & Alert notification channels, privacy-safe copy, Pause/Resume/Retry notification actions, `ForegroundInfo` builder with `FOREGROUND_SERVICE_TYPE_DATA_SYNC`)
- `app/src/main/java/com/pocketrag/app/worker/IndexingActionReceiver.kt` (`BroadcastReceiver` handling Pause/Resume/Retry actions directly from notification shade)
- `app/src/main/java/com/pocketrag/app/worker/IndexingWorker.kt` (`HiltWorker` foreground service: stale URI pruning, delta sync, per-item durable Room persistence, battery/charging constraints, Pause/Resume, completion/error alerts)
- `app/src/main/java/com/pocketrag/app/worker/IndexingScheduler.kt` (WorkManager enqueue/pause/resume/re-index orchestration + `observeWorkInfo()` surviving app closure)

### Step 4: `RagQaService` (Gemma 4 E2B Streaming Multimodal Q&A)
- `app/src/main/java/com/pocketrag/app/ai/CitationParser.kt` (parses `[Doc N]` / `[Photo N]` citations into clickable spans mapped to source items)
- `app/src/main/java/com/pocketrag/app/ai/RagQaService.kt` (unloads embedder via `ModelManager`, loads Gemma 4 E2B, sends text chunks + downscaled image thumbnails, streams `Flow<RagStreamEvent>`, closes conversation deterministically)

### Step 5: Jetpack Compose Material 3 UI & ViewModels
- **Theme, Common & Navigation:**
  - `app/src/main/java/com/pocketrag/app/ui/theme/Color.kt`, `Type.kt`, `Theme.kt` (Material 3 Dynamic Color + Light/Dark)
  - `app/src/main/java/com/pocketrag/app/ui/common/FormatUtils.kt` (bytes/date/score formatting, SAF folder name resolution, snippet term highlighting, share/open intents)
  - `app/src/main/java/com/pocketrag/app/MainActivity.kt` & `ui/navigation/PocketRagNavHost.kt`
- **Search Feature:**
  - `app/src/main/java/com/pocketrag/app/ui/search/SearchUiState.kt`, `SearchViewModel.kt`
  - `app/src/main/java/com/pocketrag/app/ui/search/SearchScreen.kt` (SearchBar, status/progress strip with Pause/Resume, FilterChips, `EmptySearchState` onboarding + SuggestionChips + Recently Indexed, Hybrid Results grid/list, contextual Ask AI FAB)
  - `app/src/main/java/com/pocketrag/app/ui/search/PhotoPreviewDialog.kt` (contains both `PhotoPreviewDialog` and `DocumentPreviewDialog`: full-screen Coil preview + Share, Open Original, Analyze with AI; document page badge, highlighted snippet, Open Original)
- **RAG Assistant Feature:**
  - `app/src/main/java/com/pocketrag/app/ui/rag/RagViewModel.kt` (includes `RagUiState`), `RagAssistantBottomSheet.kt` (editable Top-5 attachment chips, streaming output, clickable `[Doc N]` / `[Photo N]` citations)
- **Settings Feature:**
  - `app/src/main/java/com/pocketrag/app/ui/settings/SettingsViewModel.kt` (includes `SettingsUiState`), `SettingsScreen.kt` (Model cards w/ download/import/delete, Index & Storage Dashboard, MediaStore buckets & SAF folders, Matryoshka `SegmentedButton` w/ confirmation dialog, battery/OCR switches)

## Risks & Mitigations
1. **Kotlin compiler version compatibility with `litertlm-android:0.19.1`:** Newer AARs may emit Kotlin 2.2/2.3 metadata. Mitigation: check metadata during Step 1 Gradle sync and pin matching Kotlin/KSP/Compose versions cleanly.
2. **8 GB RAM OOM during model swap or image batching:** Mitigation: `ModelManager` strict `Mutex` mutual exclusion, explicit `close()` + bitmap `.recycle()` after JPEG encoding, `maxImageEdgePx = 512`, `android:largeHeap="true"`, and `onTrimMemory` unloading.
3. **Nested scroll crash in Hybrid Results (`LazyVerticalStaggeredGrid` inside `LazyColumn`):** Mitigation: render hybrid results inside a single `LazyVerticalStaggeredGrid` using `StaggeredGridItemSpan.FullLine` for headers, document cards, and section dividers — smooth native scrolling with zero nested scrollable containers!
4. **SDK compile target vs local installed SDK (`android-37.1`):** Mitigation: verify installed platforms in `/home/salvatoreucchino/Android/Sdk/platforms` and configure `compileSdk` cleanly so `./gradlew assembleDebug` succeeds offline/sandboxed once dependencies are cached.

## Proof (Verification Criteria)
- **Unit tests (`./gradlew testDebugUnitTest`):**
  - `VectorMathTest`: Matryoshka truncation (128/256/512), L2 normalization (including zero-vector guard), dot product equivalence to cosine similarity.
  - `VectorConvertersTest`: `FloatArray <-> ByteArray` round-trip fidelity and endianness.
  - `TextChunkerTest`: chunk sizing (~400–500 tokens), 10–15% overlap preservation, page number tracking.
  - `ModelManagerTest`: strict mutual exclusion via fake engines (proving Embedder is closed BEFORE Generator initializes, GPU -> CPU fallback triggers on GPU init error, `unloadAll()` closes active engine).
  - `VectorStoreRepositoryTest`: Top-K ranking, threshold filtering (`score > 0.35`), mediaType filtering, dimension mismatch isolation.
  - `CitationParserTest`: accurate parsing of `[Doc 1]`, `[Photo 2]` references and mapping back to source items.
- **Build & Static Analysis:**
  - `make build` (`./gradlew assembleDebug`) completes with `BUILD SUCCESSFUL`.
  - `make test` (`./gradlew testDebugUnitTest`) completes with 100% green unit tests.
  - `make lint` (`./gradlew lintDebug`) passes with zero error-level issues.
- **Independent Verifier Pass:** Run the `verifier` subagent in a fresh context against `spec.md`, `plan.md`, and `REVIEW.md`.

### Step 6 (v1.0 Play Store Readiness & Quick Wins — 2026-12-02)
- **Build & Security:** `app/build.gradle.kts` (`io.github.devsu88.pocketrag`, `targetSdk = 36`, `play`/`sideload` flavors, R8 + shrinkResources, `SYMBOL_TABLE`, release signing from gitignored `keystore.properties`/env), `app/proguard-rules.pro`, `app/src/sideload/AndroidManifest.xml`, `res/xml/network_security_config.xml`, `res/xml/data_extraction_rules.xml`, `res/xml/backup_rules.xml`, `data/preferences/SecretCipher.kt`.
- **v1 Quick Wins:** `domain/math/HybridScorer.kt`, `VectorStoreRepository.searchSimilar`, `ui/rag/MarkdownCitationFormatter.kt`, `ai/DeviceCapabilityChecker.kt`, OCR/document Copy + Find Similar in `PhotoPreviewDialog.kt`, live searchable status in `SearchScreen.kt`.
- **Resilient Downloads:** `worker/ModelDownloadWorker.kt`, `worker/ModelDownloadScheduler.kt`, HTTP `Range` resume & pre-flight `StatFs`/metered checks in `ModelDownloadManager.kt`, Gemma Terms acceptance gate.
- **Play Policy & Submission Kit:** `ai/AiContentReportStore.kt`, inline Report/Flag & AI disclaimer in `RagAssistantBottomSheet.kt`, About/Privacy/Legal & Gemma Terms in `SettingsScreen.kt`, `docs/privacy-policy.html`, and `docs/play-store/*`.
