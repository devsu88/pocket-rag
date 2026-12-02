# PocketRAG — Google Play Store Listing Copy

## App Name (28 / 30 chars)
`PocketRAG: Offline AI Search`

## Short Description (73 / 80 chars)
`Private offline semantic search & local AI Q&A for your photos and PDFs.`

## Full Description (~2,250 / 4,000 chars)
Search your entire photo library, screenshots, receipts, and PDF documents using natural language — **100% offline and private on your phone**.

PocketRAG combines on-device multimodal AI embeddings (**EmbeddingGemma 2**) with optional local AI Q&A (**Gemma 4 E2B**) powered by **Google AI Edge LiteRT-LM**. Your personal photos, receipts, contracts, and queries **never leave your device** — no cloud uploads, no account required, no ads.

### Key Features
- **Full-Library Offline Photo Search:** Find photos by describing what's inside (*"beach sunset"*, *"dog in the park"*, *"whiteboard diagram"*) without uploading your gallery to the cloud.
- **Receipts & Screenshot OCR:** Automatically extracts text inside screenshots and receipts on-device so you can find exact invoice numbers, totals, or store names instantly.
- **Hybrid Keyword + Semantic Search:** Combines AI understanding with exact text matching for invoice codes, dates, filenames, and IDs.
- **Find Similar Photos (Image-to-Image):** Tap any photo to instantly discover visually similar shots across your library.
- **Local PDF & Document Search:** Pick document folders via Android's Storage Access Framework to index PDF, TXT, and Markdown files with page numbers and highlighted excerpts.
- **Optional Offline Multimodal AI Assistant (Gemma 4 E2B):** Ask questions about your top retrieved photos and documents and get grounded answers with clickable `[Photo]` and `[Doc]` citations.
- **Durable Background Indexing:** Close the app while indexing — progress is saved per file with live Pause/Resume controls and silent notifications.
- **Storage & Memory Friendly:** Choose Matryoshka vector precision (128d / 256d / 512d) and strict single-model RAM orchestration built for 8 GB+ Android devices.

### Important Requirements & First-Run Downloads
- **Hardware:** 64-bit ARM (`arm64-v8a`) Android 9+ device. **8 GB RAM or higher** is recommended for optional Gemma 4 E2B Q&A (offline semantic search runs smoothly on 6 GB+ devices).
- **Local AI Model Downloads (Wi-Fi Recommended):**
  - *EmbeddingGemma 2* (~370 MB, required for offline search)
  - *Gemma 4 E2B* (~2.41 GB, optional for local AI Q&A)
  Models download directly to your device in the background with automatic resume — no account or login needed.

### Attribution & Terms
Built with Google AI Edge LiteRT-LM and Google's Gemma open models, provided under the Gemma Terms of Use and Prohibited Use Policy.

## Release Notes — v1.0.0 (`en-US`, 362 / 500 chars)
```
Initial v1.0.0 release of PocketRAG:
• 100% offline semantic + keyword hybrid search across photos, screenshots (on-device OCR), and PDF/TXT documents
• Instant "Find Similar" visual photo search
• Optional offline Gemma 4 E2B multimodal Q&A with Markdown formatting & clickable citations
• Resumable background model downloads and durable background indexing
```
