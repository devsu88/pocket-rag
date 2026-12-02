# Intent: PocketRAG — Offline Multimodal Semantic Search & Local RAG Q&A for Android

- **Author:** Product Owner / Engineering Lead
- **Date:** 2026-12-02 (v1.0 Play Store Readiness update)
- **Status:** Approved
- **Application ID:** `io.github.devsu88.pocketrag` (Play) / `io.github.devsu88.pocketrag.sideload` (Sideload); Kotlin namespace `com.pocketrag.app`

## Problem
Android users accumulate thousands of photos, screenshots, receipts, and PDF/text documents across their device. Finding a specific receipt, signed document, or photo today requires either manual scrolling or uploading personal files to cloud-hosted AI services—compromising privacy and failing completely without an internet connection.

## Proposed outcome
Deliver **PocketRAG**, a standalone, 100% offline Android application built with Jetpack Compose (Material 3) and **Google AI Edge LiteRT-LM** (`litertlm-android >= 0.18.0`) that enables:
1. **Instant offline multimodal semantic search** across Photos (`MediaStore`), Screenshots/Receipts (with on-device ML Kit OCR), and PDF/TXT documents (`Storage Access Framework`), powered by `embeddinggemma-2-text-vision-440m-litert-lm` (~300 MB) into a shared Matryoshka vector space stored locally in Room.
2. **Optional on-demand multimodal RAG Q&A** over retrieved Top-K results (both text chunks and image thumbnails) with streaming answers and clickable source citations (`[Doc 1]`, `[Photo 2]`), powered by `gemma-4-e2b-it` (~2.58 GB).
3. **Full user control & transparency** over local model downloads/imports, indexed folders, Matryoshka vector dimensions (128d / 256d / 512d), battery/charging indexing constraints, and one-tap index clearing.

## Affected users and systems
- **End users:** Privacy-conscious Android users with 8 GB+ RAM 64-bit ARM (`arm64-v8a`) devices seeking offline search and Q&A over personal photos and documents.
- **On-device Android subsystems:** `MediaStore` (photos & buckets), `Storage Access Framework` (SAF persistable URI permissions for document folders), `Room` SQLite database, `DataStore Preferences`, `WorkManager` background indexing, `Google ML Kit Text Recognition` (offline OCR), and `LiteRT-LM` native GPU/CPU runtime.
- **External systems (optional, user-initiated only):** Direct download of `.litertlm` model weights into app-private `filesDir/models/` (no user content ever leaves the device).

## Constraints
- **100% Offline Inference & Privacy:** Zero user photos, OCR text, document chunks, queries, or embeddings may ever be transmitted over the network or written to external/shared logs.
- **Strict 8 GB RAM Budget (Mutual Exclusion):** `EmbeddingGemma 2` and `Gemma 4 E2B` **must never reside in RAM simultaneously**. A centralized `ModelManager` guarded by a `Mutex` must explicitly `close()` one LiteRT-LM engine before initializing the other, with deterministic native resource cleanup and `android:largeHeap="true"`.
- **Hardware Acceleration with Fallback:** Prefer `Backend.GPU()` (and `visionBackend = Backend.GPU()`) with automatic fallback to `Backend.CPU()`.
- **No Bundled Model Weights:** `.litertlm` files are never bundled in APK `assets/`; they live in `context.filesDir/models/` via user-triggered download or local file import.
- **Clean Native UX:** Material 3 with Dynamic Color, Light/Dark themes, responsive non-blocking UI (all model init/inference off the main thread).

## Open questions
1. **EmbeddingGemma 2 document indexing prefix:** Use the verbatim spec prefix (`"title: $title | text: $content"`) or the official EmbeddingGemma 2 documentation prefix (`"task: search result | text: ..."`)?
2. **Model download & Hugging Face gating:** Should the in-app downloader support direct Hugging Face URLs with an optional user-supplied HF token (in addition to local SAF `.litertlm` file import)?
3. **PDF extraction engine:** Use pure `PdfRenderer` + ML Kit OCR (uniform handling for digital & scanned PDFs, zero extra PDF libraries) or hybrid `pdfbox-android` text extraction + ML Kit OCR fallback?
4. **Minimum Android SDK:** Target `minSdk = 26` (with runtime `READ_MEDIA_IMAGES` on API 33+ and `READ_EXTERNAL_STORAGE` fallback on API < 33) or `minSdk = 33` (Android 13+ only)?
