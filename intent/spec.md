# Specification: PocketRAG (`com.pocketrag.app`)

- **Derived from:** [intent/intent.md](intent.md)
- **Date:** 2026-11-29
- **Status:** Draft (awaiting Stage 2 sign-off & resolution of Flagged Concerns)
- **Policies applied:** `.claude/skills/on-device-ai-ram-policy/SKILL.md`, `.claude/skills/android-privacy-offline-policy/SKILL.md`

---

## 1. Architecture Overview

PocketRAG follows **MVVM + Clean Architecture** with **Hilt** dependency injection, Kotlin Coroutines/Flow, Jetpack Compose (Material 3), Room, DataStore Preferences, Coil, ML Kit Text Recognition, WorkManager, and **Google AI Edge LiteRT-LM** (`com.google.ai.edge.litertlm:litertlm-android:0.19.1`).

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

### 2.1 Verified LiteRT-LM Kotlin SDK (`litertlm-android:0.19.1`)
Hosted on Google Maven (`google()`). Verified against official Google AI Edge documentation (`developers.google.com/edge/litert-lm/embedding_models` & `developers.google.com/edge/litert-lm/android`); exact bytecode signatures will be double-checked via `javap` on the resolved AAR during Build Step 1 before writing wrappers.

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
- **Storage & Integrity:**
  - Models stored in `context.filesDir/models/`.
  - Atomic downloads via temporary `.part` file + rename on completion, size/non-empty validation (and SHA-256 verification when checksum is known), plus SAF local `.litertlm` import and deletion.
  - Exposes `StateFlow<Map<ModelId, ModelState>>` (`NotDownloaded`, `Downloading(progress, bytesDownloaded, totalBytes)`, `Importing`, `Ready(fileSizeBytes)`, `Error(message)`).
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

### 2.6 `IndexingWorker` (WorkManager) & `RagQaService` (Gemma 4 E2B)
- **`IndexingWorker` (`HiltWorker`):**
  - Runs as a unique work chain (`ExistingWorkPolicy.KEEP` / `REPLACE` on re-index).
  - Respects user preferences via WorkManager `Constraints` (`setRequiresBatteryNotLow(true)`, optional `setRequiresCharging(prefs.indexOnlyWhileCharging)`).
  - Phase 1 (Prune): Verify every stored `sourceUri` still resolves on disk/SAF; delete stale records.
  - Phase 2 (Delta discovery): Compare discovered URIs & timestamps against existing DB records to skip unchanged items (unless full re-index requested).
  - Phase 3 (Batched indexing): Process **10 items per batch**, extracting media/text, embedding via `MultimodalEmbedder`, inserting into Room, and updating progress (`IndexingProgressRepository` exposing `StateFlow<IndexingState>` + WorkManager `setProgress`) with cooperative Pause/Resume cancellation support.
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
  - When ready & query is empty: grid of clickable `SuggestionChip` queries (*"Receipts & invoices"*, *"Beach photos"*, *"Signed documents"*, *"Meeting notes"*) + a **"Recently Indexed"** horizontal/compact preview section.
- **Hybrid Results View:**
  - **Photos Section:** 2- or 3-column `LazyVerticalStaggeredGrid` (or unified `LazyColumn` with embedded responsive photo grid + document list to avoid nested scroll conflicts) with `16.dp` rounded corners, async Coil loading, subtle date badge overlay, and tap-to-open full-screen photo preview sheet/dialog with **Share**, **Open original**, and **Analyze with AI** actions.
  - **Documents Section:** `ElevatedCard` items with file type icon, title, page number badge (`Page N`), 2–3 line snippet with highlighted matching query terms, and semantic affinity score pill (e.g. `84% match`).
- **Contextual `ExtendedFloatingActionButton`:** Shown when search results are non-empty: **"✨ Ask AI about these results"** (launches `RagAssistantBottomSheet`, or prompts to install `Gemma 4 E2B` if not yet downloaded).

### 3.2 `RagAssistantBottomSheet`
- Material 3 `ModalBottomSheet`.
- Editable row of `InputChip` attachments pre-populated with Top-5 retrieved items (user can tap `×` to exclude or re-add items before submitting).
- Prompt input field + Send / Stop button.
- Model switching status banner (e.g. *"Unloading embedder & loading Gemma 4 E2B..."*) while `ModelManager` swaps engines.
- Streaming Markdown/rich text response area where inline citations (`[Doc 1]`, `[Photo 2]`) render as clickable annotated spans/chips that directly open the referenced photo preview or document viewer (`Intent.ACTION_VIEW` / in-app snippet & page viewer).

### 3.3 `SettingsScreen`
- **Local Models Management:** Cards for `EmbeddingGemma 2` (300 MB) and `Gemma 4 E2B` (2.58 GB) showing status, file size, Download (with progress & cancel), Import `.litertlm` from storage (SAF `OpenDocument`), and Delete buttons.
- **Index & Storage Dashboard:** Counts of Photos, Screenshots/OCR, Document Chunks, SQLite DB size on disk, and **Re-index all** / **Clear index** buttons (with confirmation dialog).
- **Sources & Folders:** Photo Gallery auto-indexing switch, MediaStore bucket checklist picker, and SAF document folders list with Add/Remove controls.
- **Performance Optimization:**
  - Material 3 `SingleChoiceSegmentedButtonRow` for Matryoshka dimensions: **Compact (128d)**, **Balanced (256d)**, **High Precision (512d)** — shows a confirmation warning dialog before changing, triggering full index regeneration.
  - Switches for **"Index only while charging"** and **"Auto-OCR on screenshots and receipts"**.

---

## 4. Flagged Areas of Concern (Require Product Owner Resolution Before Build)

Per Stage 2 of the AI-Native SDLC Playbook, the following technical/policy tensions were identified during design and must be resolved before implementation starts:

1. **[CONCERN-1] EmbeddingGemma 2 Document Indexing Prefix Discrepancy:**
   - The initial spec requests `"title: $title | text: $content"` (EmbeddingGemma v1 format), whereas official Google AI Edge EmbeddingGemma 2 documentation (`developers.google.com/edge/litert-lm/embedding_models`) specifies `"task: search result | text: ..."` (with `"task: search query | text: ..."` for queries).
   - **Recommendation:** Use `"task: search result | title: $title | text: $content"` or official `"task: search result | text: $title\n$content"` for optimal EmbeddingGemma 2 retrieval quality — or strictly keep `"title: $title | text: $content"` if preferred.

2. **[CONCERN-2] Model Download Source & Hugging Face License Gating:**
   - `litert-community/embeddinggemma-2-text-vision-440m-litert-lm` (Apache 2.0) and `litert-community/gemma-4-E2B-it-litert-lm` (Gemma Terms of Use) are hosted on Hugging Face. Gated Gemma repositories return HTTP 401/403 without a user Hugging Face access token.
   - **Recommendation:** Support BOTH (a) direct HTTPS download from configurable Hugging Face URLs with an optional user-provided HF token stored privately in DataStore (never logged), AND (b) offline `.litertlm` file import via Android SAF (`ACTION_OPEN_DOCUMENT`) so the app works 100% air-gapped.

3. **[CONCERN-3] PDF Text Extraction Strategy:**
   - Pure `PdfRenderer` + ML Kit OCR handles both digital and scanned PDFs uniformly with zero extra libraries, at the cost of slower indexing (~300–600 ms/page). Adding `com.tom-roush:pdfbox-android` gives instant text extraction on digital PDFs (<15 ms/page) with automatic `PdfRenderer` + ML Kit OCR fallback on image-only/scanned pages, at ~6 MB APK overhead.
   - **Recommendation:** Hybrid (`pdfbox-android` fast native text extraction + automatic `PdfRenderer` + ML Kit OCR fallback for scanned/empty pages).

4. **[CONCERN-4] Minimum Android SDK (`minSdk`):**
   - `READ_MEDIA_IMAGES` and Photo Picker/Material You are standard on Android 13+ (API 33), while many 8 GB RAM devices still run Android 11–12 (API 30–32).
   - **Recommendation:** `minSdk = 28` (or `26`), `targetSdk = 35` / `compileSdk = 36` (matching local Android SDK), handling `READ_MEDIA_IMAGES` on API 33+ and `READ_EXTERNAL_STORAGE` on API <= 32 seamlessly.
