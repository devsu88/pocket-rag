---
name: android-privacy-offline-policy
description: Enforce PocketRAG's 100% offline inference, zero-egress privacy, and Android storage/permission rules. Use whenever touching data ingestion, networking, logging, preferences, or UI onboarding.
---
# Android Privacy & Offline Policy

When writing or modifying PocketRAG features:
1. **Zero Content Egress:** Photos, OCR text, document chunks, search queries, embeddings, and RAG prompts must NEVER leave the device. Network access is strictly permitted ONLY for user-initiated HTTPS `.litertlm` model downloads (and Google ML Kit's built-in anonymous SDK diagnostics disclosed in Play Data Safety).
2. **No Sensitive Logging or Lock-Screen Leaks:** Never log OCR text, document content, user queries, file paths containing user names, or Hugging Face tokens (`Log.d`/`Log.i`/`Log.e`), and never emit raw exception messages to public lock-screen notifications.
3. **Scoped Storage & Flavor Separation:** Use `MediaStore` with runtime `READ_MEDIA_IMAGES` (API 33+) / `READ_EXTERNAL_STORAGE` (API <= 32) and SAF (`ACTION_OPEN_DOCUMENT_TREE` + `takePersistableUriPermission`) for documents. The `play` flavor MUST NEVER declare `MANAGE_EXTERNAL_STORAGE` or `WRITE_EXTERNAL_STORAGE` (isolated strictly to the `sideload` flavor manifest).
4. **Model Storage & Token Security:** Never bundle `.litertlm` weights into APK `assets/`. Publish downloads via `MediaStore.Downloads` (`Downloads/LiteRT-LM`) or app-private `context.filesDir/models/`. Always encrypt optional Hugging Face tokens at rest via `SecretCipher` (`AndroidKeyStore` AES-GCM).
