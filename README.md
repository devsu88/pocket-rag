# pocket-rag

Private, 100% offline multimodal AI search and cited Q&A for Android, running locally with Google AI Edge LiteRT-LM.

You grant read access to your photo gallery and/or pick document folders (PDF, `.txt`, `.md`), search them semantically by concept or exact receipt/invoice ID, and optionally ask questions grounded **only** in the retrieved results — each with clickable `[Photo N]` and `[Doc N]` citations. The only network access is the user-initiated model download (plus Google ML Kit's anonymous SDK diagnostics, disclosed in the [Privacy Policy](https://devsu88.github.io/pocket-rag/privacy-policy.html)).

> **Early stage.** Tested primarily on a Google Pixel 7 Pro (Android 17, 12 GB RAM, `arm64-v8a`), with strict single-model RAM mutual exclusion designed for 8 GB devices. Small on-device models can make mistakes: every answer cites its sources so you can verify them directly.

<p align="center">
  <img src="docs/play-store/assets/screenshots/02_semantic_search_results.png" width="260" alt="Offline semantic search results with similarity scores" />
  <img src="docs/play-store/assets/screenshots/03_gemma4_rag_qa.png" width="260" alt="Gemma 4 E2B cited Markdown answer with clickable Doc citations" />
  <img src="docs/play-store/assets/screenshots/04_settings_models.png" width="260" alt="Offline engine settings and local model management" />
</p>

## What it does

- **Photos & screenshot OCR.** Indexes your selected `MediaStore` photo folders locally into a shared text+vision vector space, and runs on-device Google ML Kit OCR on screenshots and receipts so text inside images is searchable and copyable in one tap.
- **Documents (SAF).** Indexes digital PDFs, `.txt`, and `.md` files from folders you explicitly pick through Android's Storage Access Framework, chunked with page metadata.
- **Hybrid semantic search & Find Similar.** Combines Matryoshka cosine similarity (`128d`, `256d`, or `512d`) with token-boundary lexical boosting and exact structured-ID admission (such as `INV-2026-042`). Tap **Similar** on any photo preview for instant zero-inference image-to-image search.
- **Cited multimodal Q&A.** Tap **Ask AI about these results** to stream a Markdown answer from Gemma 4 E2B over the selected photos and document excerpts. Clicking `[Photo N]` or `[Doc N]` jumps straight to the source; includes Copy, Share, and an in-app Report tool.
- **Resilient background model downloads.** Downloads `.litertlm` weights over HTTPS with HTTP `Range` resume, storage headroom (`StatFs`) and metered-network checks, a one-time Gemma Terms prompt, and an ongoing notification with a Cancel action.

## Models

| Role | Model | Size on disk | Required |
|---|---|---:|---|
| Multimodal search index (text + vision embeddings) | EmbeddingGemma 2 (440M) | ~370 MB | Required |
| Optional multimodal RAG Q&A | Gemma 4 E2B (`gemma-4-E2B-it`) | ~2.41 GB | Optional |

Both models are subject to the [Gemma Terms of Use](https://ai.google.dev/gemma/terms) and [Prohibited Use Policy](https://ai.google.dev/gemma/prohibited_use_policy), are downloaded directly by the user on-device into `Downloads/LiteRT-LM` (or imported into app-private storage), and are not committed to this repository.

### Memory management

To stay safe on 8 GB Android phones, `ModelManager` enforces strict `Mutex` mutual exclusion:

- `EmbeddingEngine` (EmbeddingGemma 2) and generative `Engine` (Gemma 4 E2B) are **never** loaded in RAM at the same time.
- Switching between search/indexing and Q&A deterministically closes the active native engine before initializing the next.
- Both engines try GPU acceleration first and fall back to CPU automatically if GPU initialization fails.
- Devices below 7 GB detected RAM receive a heads-up advisory before downloading Gemma 4 E2B.

## How it works

- **UI:** Kotlin, Jetpack Compose, Material 3 (*Obsidian & Aurora Teal* palette with an optional Android 12+ Wallpaper Dynamic Color toggle), Hilt, Navigation Compose.
- **Storage:** Room SQLite database (`filesDir`) storing Matryoshka `FloatArray` vectors, OCR snippets, and document chunks, plus Jetpack DataStore with Android Keystore AES-256-GCM encryption (`SecretCipher`) for the optional Hugging Face token. `allowBackup="false"` and cloud/device-transfer extraction rules exclude all local data.
- **Inference:** Google AI Edge LiteRT-LM `0.20.0` (`EmbeddingEngine` and generative `Engine`), with `arm64-v8a` native libraries verified at `0x4000` (16 KB) ELF page alignment.
- **Ingestion:** `IndexingWorker` (`WorkManager` foreground `dataSync` service) extracts text from PDFs via PDFBox-Android, runs ML Kit OCR on screenshots/receipts, downscales images for vision embeddings, and indexes incrementally without blocking search.
- **Search:** `VectorStoreRepository` + `HybridScorer` fuse cosine similarity with lexical/ID boosts; `MarkdownCitationFormatter` renders bold/italic/code/lists while preserving clickable `[Photo N]` and `[Doc N]` spans.

## Distribution flavors

| Flavor | Application ID | Shared folder behavior |
|---|---|---|
| `play` | `io.github.devsu88.pocketrag` | Google Play compliant. Strips `MANAGE_EXTERNAL_STORAGE` and `WRITE_EXTERNAL_STORAGE`. In-app downloads save to `Downloads/LiteRT-LM` via `MediaStore.Downloads`; imported files copy cleanly once into app-private storage without creating `(1)` duplicates. |
| `sideload` | `io.github.devsu88.pocketrag.sideload` | Optional All Files Access (`MANAGE_EXTERNAL_STORAGE`) for zero-copy auto-discovery of `.litertlm` weights placed in `Downloads/LiteRT-LM` by other local AI apps. |

## Requirements

- **Device:** Android 9+ (`minSdk = 28`, `targetSdk = 36`), `arm64-v8a` CPU/GPU. 8 GB+ RAM recommended for Gemma 4 E2B Q&A; ~3 GB free storage for both models.
- **Build environment:** JDK 17, Android SDK with `compileSdk = 37.1` (and build tools), Gradle wrapper (`./gradlew`).

## Build & Run

```bash
# Build debug APKs for both flavors
make build

# Install the Google Play flavor on a connected device
./gradlew installPlayDebug

# Or install the sideload flavor (supports zero-copy Downloads/LiteRT-LM direct access)
./gradlew installSideloadDebug
```

### Signed Play Store release bundle (AAB)

Create a gitignored `keystore.properties` in the repository root (see [`docs/play-store/PUBLISHING_CHECKLIST.md`](docs/play-store/PUBLISHING_CHECKLIST.md) for full instructions):

```properties
storeFile=/absolute/path/to/pocketrag-upload.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=pocketrag-upload
keyPassword=YOUR_KEY_PASSWORD
```

Then run:

```bash
make check
make release-bundle
```

This outputs the R8-minified, signed App Bundle at `app/build/outputs/bundle/playRelease/app-play-release.aab` and its deobfuscation map at `app/build/outputs/mapping/playRelease/mapping.txt`.

## Development

- **One command checks everything:** `make check` builds both `playDebug` and `sideloadDebug`, runs all 50 JVM unit tests on both flavors (`testPlayDebugUnitTest` and `testSideloadDebugUnitTest`), and runs Android Lint on `playDebug` and `playRelease`. Unit tests use fake LiteRT-LM engine handles and require no model weights on disk.
- **Individual targets:** `make build`, `make test`, `make lint`, `make release-bundle`, `make clean`.

### Layout

| Path | Contents |
|---|---|
| `app/src/main/java/com/pocketrag/app/ai/` | LiteRT-LM engine handles, `ModelManager` RAM mutex, `ModelDownloadManager`, `SharedModelResolver`, `MultimodalEmbedder`, `RagQaService` |
| `app/src/main/java/com/pocketrag/app/data/` | Room vector DB, `VectorStoreRepository`, encrypted `PreferencesRepository` (`SecretCipher`) |
| `app/src/main/java/com/pocketrag/app/domain/` | `VectorMath`, `HybridScorer`, `TextChunker`, domain models |
| `app/src/main/java/com/pocketrag/app/ingestion/` | MediaStore + SAF extractors, PDFBox + ML Kit OCR |
| `app/src/main/java/com/pocketrag/app/worker/` | `IndexingWorker`, `ModelDownloadWorker`, ongoing notifications & cancel receiver |
| `app/src/main/java/com/pocketrag/app/ui/` | Compose screens (`search/`, `rag/`, `settings/`), *Obsidian & Aurora Teal* theme |
| `app/src/sideload/` | Sideload-only manifest overlay (`MANAGE_EXTERNAL_STORAGE`) |
| `app/src/test/` | JVM unit tests (50 tests across 13 suites) |
| `docs/` | Live GitHub Pages [Privacy Policy](docs/privacy-policy.html) and Play Store submission kit (`docs/play-store/`) |
| `intent/` | Product intent, technical specification, and implementation plan |

### How it was built

The project follows the [AI-native SDLC playbook](https://claude.com/resources/articles/the-ai-native-sdlc-playbook): intent, spec, plan, test-backed implementation, and independent verification. `CLAUDE.md` documents the architectural invariants, `REVIEW.md` defines the review checklist, and `.claude/hooks/guard-secrets.sh` blocks committing keystores, `.aab`, or `.litertlm` files.

## Known limitations

- Small on-device models (EmbeddingGemma 2 / Gemma 4 E2B) can still hallucinate or miss subtle visual details; always verify answers via the inline citations.
- Under Android 11+ Scoped Storage (`play` flavor), `.litertlm` files placed in `Downloads/LiteRT-LM` by other apps or previous installs cannot be auto-discovered without `MANAGE_EXTERNAL_STORAGE` — they must be imported once via **Import .litertlm** (which copies them cleanly into app-private storage).
- Devices with less than 8 GB RAM may experience slow generation or OOM pressure with Gemma 4 E2B (semantic search with EmbeddingGemma 2 works well).
- UI strings are currently English-only (semantic search and Gemma 4 Q&A work across multiple languages).

## Not supported yet

- Word (`.docx`), Excel (`.xlsx`), and PowerPoint (`.pptx`) ingestion.
- OCR for multi-page scanned-only PDFs without embedded text (ML Kit OCR currently targets screenshots/receipts).
- Multi-turn persistent chat history across sessions.
- Non-`arm64-v8a` ABIs (`x86_64` emulators).

## Privacy & License

- **Privacy Policy:** [https://devsu88.github.io/pocket-rag/privacy-policy.html](https://devsu88.github.io/pocket-rag/privacy-policy.html)
- **Dependencies & models:** LiteRT-LM, Jetpack Compose, Room, WorkManager, DataStore, Hilt, Coil, and PDFBox-Android are licensed under Apache-2.0. Google ML Kit Text Recognition is subject to the Google APIs Terms of Service. Gemma models are provided under the [Gemma Terms of Use](https://ai.google.dev/gemma/terms) and are downloaded on-device, not shipped in this repository.
