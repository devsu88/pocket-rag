---
name: android-privacy-offline-policy
description: Enforce PocketRAG's 100% offline inference, zero-egress privacy, and Android storage/permission rules. Use whenever touching data ingestion, networking, logging, preferences, or UI onboarding.
---
# Android Privacy & Offline Policy

When writing or modifying PocketRAG features:
1. **Zero Content Egress:** Photos, OCR text, document chunks, search queries, embeddings, and RAG prompts must NEVER leave the device. Network access is strictly permitted ONLY for user-initiated `.litertlm` model file downloads.
2. **No Sensitive Logging:** Never log OCR text, document content, user queries, file paths containing user names, or Hugging Face tokens (`Log.d`/`Log.i`/`Log.e`).
3. **Scoped Storage & Permissions:** Use `MediaStore` with runtime `READ_MEDIA_IMAGES` (API 33+) / `READ_EXTERNAL_STORAGE` (API <= 32) and SAF (`ACTION_OPEN_DOCUMENT_TREE` + `takePersistableUriPermission`) for documents. Never request `MANAGE_EXTERNAL_STORAGE`.
4. **Model Storage:** Store `.litertlm` files exclusively in app-private `context.filesDir/models/`. Never bundle model weights into APK `assets/`.
