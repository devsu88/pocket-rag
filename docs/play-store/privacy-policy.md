# PocketRAG Privacy Policy

- **Application ID:** `io.github.devsu88.pocketrag`
- **Developer:** devsu88
- **Effective Date:** December 2, 2026
- **Hosted URL (GitHub Pages):** `https://devsu88.github.io/pocket-rag/privacy-policy.html`
- **Contact:** `developer.su120188@gmail.com`

## Core Privacy Guarantee
PocketRAG processes your photos, screenshots, OCR text, PDF/text documents, search queries, vector embeddings, and AI Q&A prompts **100% locally on your device**. None of your personal files or queries are ever uploaded to developer servers or cloud AI APIs.

## 1. On-Device Data Processing
- **Photos & Screenshots:** Indexed locally via Android `MediaStore` into a local SQLite database inside app-private storage.
- **Documents (PDF, TXT, Markdown):** Accessed strictly inside folders you explicitly authorize via Android Storage Access Framework (SAF).
- **AI Models:** EmbeddingGemma 2 and Gemma 4 E2B execute locally via Google AI Edge LiteRT-LM.
- **Backup Exclusion:** Cloud backup and device-to-device data extraction are explicitly disabled (`allowBackup="false"`, `data_extraction_rules.xml`, `backup_rules.xml`).

## 2. Network Usage
- Strictly limited to user-initiated HTTPS downloads of open-weight `.litertlm` model files (e.g., from Hugging Face).
- Optional Hugging Face tokens entered under *Settings → Advanced* are encrypted at rest with Android Keystore (`AES-256-GCM`), never logged, and transmitted only over HTTPS to `huggingface.co`.

## 3. Google ML Kit SDK Diagnostics
PocketRAG uses Google ML Kit Text Recognition for offline OCR. User images and extracted text **never** leave the device. As documented by Google, the ML Kit SDK transmits limited anonymous technical diagnostics (app version, device model, OS version, hardware accelerator info, per-installation diagnostic ID) encrypted in transit to Google for SDK diagnostics and performance telemetry.

## 4. Permissions
- `READ_MEDIA_IMAGES` (API 33+) / `READ_EXTERNAL_STORAGE` (API ≤ 32): Full-library offline photo & receipt indexing.
- `POST_NOTIFICATIONS`: Optional background progress and completion alerts (privacy-safe: never shows filenames or content).
- `FOREGROUND_SERVICE_DATA_SYNC`: Durable background indexing and resumable model weight downloads.
- `INTERNET` / `ACCESS_NETWORK_STATE`: User-initiated HTTPS model downloads and metered-network detection.

## 5. Data Control & Deletion
Use **Clear index**, remove SAF folders, delete local `.litertlm` models, revoke permissions, or uninstall the app to permanently remove all local data. Original user files are never altered.

## 6. Contact
Questions or requests: `developer.su120188@gmail.com`
