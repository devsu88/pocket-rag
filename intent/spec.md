# Specification: PocketRAG (`com.pocketrag.app`)

- **Derived from:** [intent/intent.md](intent.md)
- **Date:** 2026-11-29
- **Status:** Approved (2026-11-29 — all 4 Flagged Concerns resolved by Product Owner)
- **Policies applied:** `.claude/skills/on-device-ai-ram-policy/SKILL.md`, `.claude/skills/android-privacy-offline-policy/SKILL.md`

---

## 1. Architecture Overview

PocketRAG follows **MVVM + Clean Architecture** with **Hilt** dependency injection, Kotlin Coroutines/Flow, Jetpack Compose (Material 3), Room, DataStore Preferences, Coil, ML Kit Text Recognition, WorkManager, and **Google AI Edge LiteRT-LM** (`com.google.ai.edge.litertlm:litertlm-android:0.20.0`).

```mermaid
flowchart TB
  subgraph UI ["Presentation (Jetpack Compose M3)"]
    SS["SearchScreen + SearchViewModel"]
    RBS["RagAssistantBottomSheet + RagViewModel"]
    SET["SettingsScreen + SettingsViewModel"]
  end

  subgraph Domain ["Domain & AI Orchestration"]
    MM["ModelManager (Mutex RAM Orchestrator)"]
    ME["MultimodalEmbedder (EmbeddingGemma 2)"]
    RQ["RagQaService (Gemma 4 E2B)"]
    DME["DocumentAndMediaExtractor (MediaStore + SAF + ML Kit OCR)"]
    IW["IndexingWorker (WorkManager)"]
  end

  subgraph Data ["Local Persistence (100% Offline)"]
    VS["VectorStoreRepository"]
    DB[("Room SQLite: IndexedItemEntity")]
    DS[("DataStore Preferences")]
    FS[("filesDir/models/*.litertlm")]
  end

  SS --> ME
  SS --> VS
  SS --> IW
  RBS --> RQ
  SET --> MM
  SET --> VS
  SET --> DS
  IW --> DME
  IW --> ME
  IW --> VS
  ME --> MM
  RQ --> MM
  MM --> FS
  VS --> DB
```

---

## 2. AI Runtime & Backend Specification

### 2.1 Verified LiteRT-LM Kotlin SDK (`litertlm-android:0.20.0`)
Hosted on Google Maven (`google()`). Verified via `javap` against `litertlm-android-0.20.0.aar` bytecode (compiled with Kotlin `2.4.0` metadata; project uses Kotlin `2.4.21` + AGP `9.5.3` + Gradle `9.9.3`).

- **Required `AndroidManifest.xml` declarations:**
  - `android:largeHeap="true"` on `<application>`
  - GPU native libraries inside `<application>`:
    ```xml
    <uses-native-library android:name="libvndksupport.so" android:required="false" />
    <uses-native-library android:name="libOpenCL.so" android:required="false" />
    ```
- **Embedding API (`EmbeddingGemma 2`):**
  - `EmbeddingEngineConfig(modelPath, backend = Backend.GPU(), visionBackend = Backend.GPU())`
  - `EmbeddingEngine(config)` (`AutoCloseable`) -> `initialize()`, `computeEmbedding(listOf(InputData.Text(...)))`, `computeEmbedding(listOf(InputData.Image(bytes)))`, `close()`
- **Generative Multimodal VLM API (`Gemma 4 E2B`):**
  - `EngineConfig(modelPath, backend = Backend.GPU(), visionBackend = Backend.GPU(), cacheDir = context.cacheDir.path, maxNumTokens = 4096)`
  - `Engine(config)` (`AutoCloseable`) -> `initialize()`, `createConversation(ConversationConfig(...))`, `close()`
  - `Conversation` (`AutoCloseable`) -> `sendMessageAsync(Contents.of(Content.ImageBytes(...), Content.Text(...))): Flow<Message>`, `close()`

### 2.2 `ModelManager` & Strict RAM Mutual Exclusion
- **Model Registry (`ModelSpec`):**
  1. `EMBEDDING_GEMMA_2`: `embeddinggemma-2-text-vision-440m.litertlm` (~300 MB, required for search & indexing).
  2. `GEMMA_4_E2B`: `gemma-4-E2B-it.litertlm` (~2.58 GB, optional on-demand for RAG Q&A).
- **Storage & Integrity (Shared `Downloads/LiteRT-LM` + Private Fallback):**
  - Models are downloaded directly into the public shared folder **`Downloads/LiteRT-LM`** (`/storage/emulated/0/Download/LiteRT-LM`) so any local-AI app on the device (e.g., Edge Copilot, AI Edge Gallery) can discover or import the same `.litertlm` file without re-downloading.
  - **Zero-Copy Direct Sharing (Optional):** Declares optional `MANAGE_EXTERNAL_STORAGE` (All Files Access). When granted, PocketRAG directly reads, writes, and auto-discovers `.litertlm` files placed in `Downloads/LiteRT-LM` by any app (matching canonical filenames or case-insensitive family aliases) with zero file duplication.
  - **Zero-Permission Fallback:** When `MANAGE_EXTERNAL_STORAGE` is not granted (`play` flavor), downloads stream directly into an `IS_PENDING = 1` `MediaStore.Downloads` entry inside `Downloads/LiteRT-LM` with HTTP `Range` resume (`1x` disk space, zero post-download copy), finalizing atomically in-place via `IS_PENDING = 0` and falling back to app-private `context.filesDir/models/` only on cross-app filename collisions or OEM FUSE read restrictions.
  - Existing models stored in app-private `filesDir/models/` can be migrated in one tap via **"Move to Downloads/LiteRT-LM"** in Settings (with pre-flight temporary free-space check). Deleting a shared model prompts with a confirmation warning that other local-AI apps may depend on it.
  - Exposes `StateFlow<Map<ModelId, ModelFileState>>` (`NotDownloaded`, `Downloading(progress, bytesDownloaded, totalBytes)`, `Importing(progress)`, `Ready(fileSizeBytes, location)`, `Error(message)`).
- **RAM Orchestration (`Mutex`):**
  - A single `Mutex` guards all engine lifecycle transitions (`activeEngineState`: `None`, `Embedder(EmbeddingEngine)`, `Generator(Engine)`).
  - Switching from Embedder -> Generator **must** `close()` the `EmbeddingEngine`, null out references, and wait for cleanup before initializing `Gemma 4 E2B` `Engine` — and vice versa.
  - Hardware acceleration tries `Backend.GPU()` + `visionBackend = Backend.GPU()`; on initialization failure (`LiteRtLmJniException` / runtime exception), cleanly closes partial state and falls back automatically to `Backend.CPU()` + `visionBackend = Backend.CPU()`.
  - Exposes `unloadAll()` for low-memory (`onTrimMemory`) and shutdown cleanup.

### 2.3 `MultimodalEmbedder` (EmbeddingGemma 2)
- Acquires the embedder engine exclusively via `ModelManager.withEmbeddingEngine { ... }`.
- **Asymmetric Prompt Formatting:**
  - User search queries: `"task: search query | text: ${query.trim()}"`
  - Document/text indexing: see **Flagged Concern #1** (defaulting to configurable formatter so policy decision is cleanly isolated in one function).
  - Images: decode/downscale bitmap to max **512px** (configurable up to 768px) on the longest edge, compress to JPEG/PNG bytes in memory (recycling intermediate bitmaps deterministically), pass via `InputData.Image(bytes)`.
- **Matryoshka Truncation & L2 Normalization (`VectorMath`):**
  - Pure, unit-tested Kotlin utility:
    1. Validate raw vector length >= target dimension (`128`, `256` default, or `512`).
    2. Truncate prefix `[0 until targetDim]`.
    3. Compute L2 norm $\sqrt{\sum x_i^2}$; divide each component by norm (guarding zero-norm vectors against `NaN`).
    4. Cosine similarity between any two stored/query L2-normalized vectors reduces to a pure `dotProduct(a, b)`.

### 2.4 `DocumentAndMediaExtractor` (Ingestion)
- **Photos (`MediaStore`):**
  - Query `MediaStore.Images.Media.EXTERNAL_CONTENT_URI` filtered by enabled folder buckets (`BUCKET_DISPLAY_NAME`).
  - Extract URI, display name, date modified/added timestamp, folder bucket, and downscaled bitmap (`inSampleSize` + longest-edge scaling <= 512px).
  - Heuristic detection for screenshots/receipts (bucket name containing `screenshot` / `receipt` / `scan`, or when Auto-OCR setting is enabled): run offline **Google ML Kit Text Recognition** (`TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)`). If meaningful text is extracted (e.g. >= 15 non-whitespace chars), emit an item with `MediaType.SCREENSHOT_OCR` (or hybrid visual + OCR text snippet); otherwise `MediaType.IMAGE`.
- **Documents (`SAF` / PDF / TXT):**
  - Traverse user-selected SAF tree URIs (`DocumentFile.fromTreeUri`) with persisted read permissions (`takePersistableUriPermission`).
  - Support `.txt`, `.md`, and `.pdf`.
  - PDF extraction (see **Flagged Concern #3**): extract text page-by-page preserving 1-indexed `pageNumber`.
  - **Semantic Chunker (`TextChunker`):** Split text into chunks of **~400–500 tokens** (~1,600–2,000 chars or word-piece proxy ~420 words) with **10–15% overlap** (~50–65 words), respecting paragraph/sentence boundaries where possible, preserving `pageNumber` and `title`.

### 2.5 `VectorStoreRepository` (Room Persistence + Top-K Search)
- **Room Entity (`IndexedItemEntity`):**
  - `id: Long` (`@PrimaryKey(autoGenerate = true)`)
  - `sourceUri: String` (indexed; composite uniqueness with `chunkIndex` / `mediaType` to prevent duplicates while allowing multi-chunk PDFs and pruning deleted URIs)
  - `chunkIndex: Int` (0 for images/single items, 0..N for document chunks)
  - `folderBucket: String`
  - `mediaType: MediaType` (`IMAGE`, `SCREENSHOT_OCR`, `DOCUMENT_CHUNK`)
  - `title: String`
  - `contentSnippet: String`
  - `pageNumber: Int?`
  - `timestamp: Long`
  - `embeddingDim: Int`
  - `embeddingBlob: ByteArray` (little-endian IEEE-754 floats via `ByteBuffer`)
- **Converters:** `FloatArray <-> ByteArray` using `ByteBuffer.allocate(size * 4).order(ByteOrder.LITTLE_ENDIAN)` + `MediaType <-> String`.
- **Top-K Search (`searchTopK`):**
  - Filter by `embeddingDim == activeDim` and optional `mediaType` filter.
  - Stream/load candidate blobs and compute fast dot product in memory against the L2-normalized query vector.
  - Filter by `score > 0.35f` (configurable threshold), sort descending, return Top-K (`SearchResult` wrapping item + similarity score).
- **Dashboard Metrics:** Total counts by `MediaType`, DB file size on disk (`context.getDatabasePath("pocketrag.db").length()`), and `clearAll()`.

### 2.6 `IndexingWorker` (WorkManager Foreground Service), Notifications & `RagQaService`
- **`IndexingWorker` (`HiltWorker` + `dataSync` Foreground Service):**
  - Promotes itself via `setForeground(ForegroundInfo(..., FOREGROUND_SERVICE_TYPE_DATA_SYNC))` so background indexing continues reliably even when the user closes or swipes away the app.
  - Persists each indexed item durably into Room immediately upon embedding completion (preventing loss of already-processed items on pause, app closure, or OS process death). Full re-index clears the DB once prior to enqueueing rather than inside worker retries, guaranteeing resumability.
  - Respects user preferences via WorkManager `Constraints` (`setRequiresBatteryNotLow(true)`, optional `setRequiresCharging(prefs.indexOnlyWhileCharging)`).
  - Phase 1 (Prune): Verify every stored `sourceUri` still resolves on disk/SAF; delete stale records.
  - Phase 2 (Delta discovery): Compare discovered URIs & timestamps against existing DB records to skip unchanged items automatically.
  - Phase 3 (Batched progress & WorkManager sync): Process items in 10-item reporting windows, emitting both WorkManager `setProgress` (surviving app restarts) and `IndexingProgressRepository` `StateFlow`.
- **Notification System (`IndexingNotificationManager` + `IndexingActionReceiver`):**
  - Channel 1 (`pocketrag_indexing_progress`, low importance): Ongoing progress notification with percentage bar and **Pause** action button; never exposes filenames or user content.
  - Channel 2 (`pocketrag_indexing_alerts`, default importance): Completion, Paused (with **Resume** action), and Interrupted (with **Retry** action) alert notifications. Requests `POST_NOTIFICATIONS` at runtime on Android 13+.
- **`RagQaService`:**
  - Input: user question + selected Top-K context items (text chunks + downscaled image thumbnails <= 512px).
  - Builds a structured prompt assigning stable citation IDs (`[Doc 1]`, `[Photo 2]`, etc.) and instructing Gemma 4 E2B to cite sources inline using those exact tags and remain grounded strictly in the provided local context.
  - Uses `ModelManager.withGenerativeEngine { engine -> ... }` (which atomically unloads `EmbeddingGemma 2` first!).
  - Streams `Flow<RagStreamEvent>` (`LoadingModel`, `Token(delta)`, `Completed(fullText, citations)`, `Error(message)`), with deterministic `conversation.close()` in `finally` / `use`.

---

## 3. UI / UX Specification (Jetpack Compose + Material 3)

- **Theme:** Material 3 with `dynamicDarkColorScheme` / `dynamicLightColorScheme` on Android 12+ and clean tonal fallback palettes; automatic Light/Dark mode support.
- **Navigation (`NavHost`):** `SearchRoute` <-> `SettingsRoute` (plus modal full-screen preview dialog and `RagAssistantBottomSheet`).

### 3.1 `SearchScreen`
- **Top Bar & SearchBar:** Material 3 `SearchBar` / `DockedSearchBar` with placeholder *"Search photos, receipts, PDFs, or ask AI..."*, clear button, and Settings icon button.
- **Status / Progress Bar:** Subtle status strip showing *"N items ready offline"* when idle, or a thin `LinearProgressIndicator` with percentage, processed/total count, and Pause/Resume button while `IndexingWorker` runs.
- **Quick Filter Chips:** Horizontally scrollable `FilterChip` row: **All**, **Photos**, **Documents**, **Screenshots & Receipts**.
- **Empty / Onboarding State (`EmptySearchState`):**
  - If required model (`EmbeddingGemma 2`) is missing or media/document permissions aren't set up: step-by-step privacy-first onboarding card (*"100% Private & Offline: your files never leave your phone"*) with actions to grant photo permissions, pick SAF document folders, and download/import `EmbeddingGemma 2` (300 MB) and optionally `Gemma 4 E2B` (2.58 GB).
  - When ready & query is empty: grid of clickable `SuggestionChip` queries (*"Receipts & invoices"*, *"Beach photos"*, *"Signed documents"*, *"Meeting notes"*) + a **"Recently Indexed"** horizontal/compact preview section deduplicated by `sourceUri` (1 card per distinct document, never 1 per chunk; distinct document counts also reflected in `observeTotalCount` / `observeCountByType` with Room schema preserved at `v1`).
- **Hybrid Results View:**
  - **Photos Section:** 2- or 3-column `LazyVerticalStaggeredGrid` (or unified `LazyColumn` with embedded responsive photo grid + document list to avoid nested scroll conflicts) with `16.dp` rounded corners, async Coil loading, subtle date badge overlay, and tap-to-open full-screen photo preview sheet/dialog with **Share**, **Open original**, and **Analyze with AI** actions.
  - **Documents Section:** `ElevatedCard` items with file type icon, title, page number badge (`Page N`), 2–3 line snippet with highlighted matching query terms, and semantic affinity score pill (e.g. `84% match`).
- **Contextual `ExtendedFloatingActionButton`:** Shown when search results are non-empty: **"✨ Ask AI about these results"** (launches `RagAssistantBottomSheet`, or prompts to install `Gemma 4 E2B` if not yet downloaded).

### 3.2 `RagAssistantBottomSheet`
- Material 3 `ModalBottomSheet` using `contentWindowInsets = { WindowInsets(0) }` + `WindowInsets.navigationBars.union(WindowInsets.ime)` with a shrink-to-fit scrollable middle body so the prompt input field + Send button always remain visible directly above the software keyboard on edge-to-edge devices.
- Editable row of `InputChip` attachments pre-populated with Top-5 retrieved items (user can tap `×` to exclude or re-add items before submitting).
- Prompt input field + Send / Stop button.
- Model switching status banner (e.g. *"Unloading embedder & loading Gemma 4 E2B..."*) while `ModelManager` swaps engines.
- Streaming Markdown/rich text response area where inline citations (`[Doc 1]`, `[Photo 2]`) render as clickable annotated spans/chips that directly open the referenced photo preview or document viewer (`Intent.ACTION_VIEW` / in-app snippet & page viewer).

### 3.3 `SettingsScreen`
- **Local Models Management:** Shared Models Folder (`Downloads/LiteRT-LM`) banner with direct-access status toggle / Android Settings link + Rescan button; cards for `EmbeddingGemma 2` (300 MB) and `Gemma 4 E2B` (2.58 GB) showing status, storage location badge (`Downloads/LiteRT-LM` vs `App Storage`), file size, Download (with progress & cancel), Import `.litertlm` from storage (SAF `OpenDocument`), Move to Shared Folder (for private models), and Delete (with confirmation for shared models).
- **Index & Storage Dashboard:** Counts of Photos, Screenshots/OCR, Document Chunks, SQLite DB size on disk, and **Re-index all** / **Clear index** buttons (with confirmation dialog).
- **Sources & Folders:** Photo Gallery auto-indexing switch, MediaStore bucket checklist picker, and SAF document folders list with Add/Remove controls.
- **Performance Optimization:**
  - Material 3 `SingleChoiceSegmentedButtonRow` for Matryoshka dimensions: **Compact (128d)**, **Balanced (256d)**, **High Precision (512d)** — shows a confirmation warning dialog before changing, triggering full index regeneration.
  - Switches for **"Index only while charging"** and **"Auto-OCR on screenshots and receipts"**.

---

## 4. Flagged Areas of Concern (Resolved — 2026-11-29)

All four concerns were reviewed and approved by the Product Owner before Build:

1. **[CONCERN-1 — RESOLVED] EmbeddingGemma 2 Document Indexing Prefix:**
   - **Decision:** Use official EmbeddingGemma 2 prefix format: `"task: search result | title: $title | text: $content"` (and `"task: search query | text: $query"` for search queries).

2. **[CONCERN-2 — RESOLVED] Model Download Source & Hugging Face License Gating:**
   - **Decision:** Support both direct Hugging Face HTTPS downloads (with optional user-supplied HF token stored privately in DataStore, never logged) AND offline local `.litertlm` file import via SAF (`ACTION_OPEN_DOCUMENT`).

3. **[CONCERN-3 — RESOLVED] PDF Text Extraction Strategy:**
   - **Decision:** Hybrid extraction — use `com.tom-roush:pdfbox-android` for fast native text extraction per page, automatically falling back to `PdfRenderer` + Google ML Kit OCR on scanned/image-only pages with sparse text.

4. **[CONCERN-4 — RESOLVED] Minimum Android SDK (`minSdk`):**
   - **Decision:** `minSdk = 28` (handling `READ_MEDIA_IMAGES` on API 33+ and `READ_EXTERNAL_STORAGE` on API <= 32 seamlessly).

---

## v1.0 Quick Wins & Play Store Release Addendum (2026-12-02)
1. **Distribution & Target SDK:**
   - `applicationId = "io.github.devsu88.pocketrag"`, `compileSdk = 37.1` (GA), `targetSdk = 36` (Android 16 Play Store requirement), `minSdk = 28`.
   - Product flavors (`distribution` dimension): `play` (strictly removes `MANAGE_EXTERNAL_STORAGE` for Google Play policy compliance) and `sideload` (`applicationIdSuffix = ".sideload"`, retains optional `MANAGE_EXTERNAL_STORAGE` for cross-app zero-copy sharing in `Downloads/LiteRT-LM`).
2. **v1 Product Quick Wins:**
   - **Hybrid Keyword + Semantic Search (`HybridScorer`):** Boosts exact lexical token/phrase matches across title, OCR text, and document chunks alongside L2-normalized dot-product similarity.
   - **Image-to-Image Similarity (`VectorStoreRepository.searchSimilar`):** Instant visual similarity search from any photo preview using its persisted Room vector (zero AI inference).
   - **Markdown + Copy/Share RAG Answers (`MarkdownCitationFormatter`):** Renders Gemma 4 E2B Markdown (headings, bold, italic, inline code, bullets) while preserving clickable `[Photo N]` / `[Doc N]` spans, plus Copy & Share actions.
   - **1-Tap Copy OCR & Document Excerpts:** Selectable text and Copy action in `PhotoPreviewDialog` and `DocumentPreviewDialog`.
   - **Live Searchable Indexing Status:** Shows `"Indexing X% • N items already searchable"` while `IndexingWorker` runs.
   - **Device RAM Guardrail (`DeviceCapabilityChecker`):** Non-blocking advisory before downloading/running Gemma 4 E2B on devices with < 7 GB reported RAM.
3. **First-Run Resilient Model Lifecycle (`ModelDownloadWorker`):**
   - WorkManager `dataSync` foreground worker surviving navigation/app close, ongoing notification with Cancel action, HTTP `Range` resumable `.part` downloads, `StatFs` free-space pre-flight check (+500 MB headroom), metered/cellular confirmation prompt, one-time Gemma Terms acceptance gate, exact live sizes (`387,710,976 B` / `2,588,147,712 B`, public HTTP 200), and zero-permission auto-creation of `Downloads/LiteRT-LM` via `MediaStore.Downloads`.
4. **Security & Google Play Policy Compliance:**
   - R8 minification (`isMinifyEnabled = true`, `isShrinkResources = true`), `SYMBOL_TABLE` native debug symbols, gitignored `keystore.properties` / env-var signing.
   - Android Keystore AES-GCM encryption at rest for optional Hugging Face token (`SecretCipher`), explicit `network_security_config.xml` (cleartext disabled), `data_extraction_rules.xml` & `backup_rules.xml`, and SAF `displayName` path-traversal sanitization.
   - Mandatory Google Play AI-Generated Content inline Report/Flag flow + local privacy-safe report counter (`AiContentReportStore`), AI accuracy disclaimer, Gemma Prohibited Use system prompt guardrails, and Settings **About, Privacy & Legal** section (Privacy Policy at `https://devsu88.github.io/pocket-rag/privacy-policy.html`, Gemma Terms notice, Open-Source Licenses, support email `developer.su120188@gmail.com`).
