# PocketRAG — Google Play Console Policy Declarations Guide

Use the exact answers and justification scripts below when completing **App Content** in Google Play Console.

---

## 1. Data Safety Form

> **Why "Data collected = Yes"?**
> User photos, OCR text, PDFs, queries, embeddings, and AI prompts **never leave the device**.
> However, PocketRAG bundles `com.google.mlkit:text-recognition` for offline OCR, which includes Google DataTransport (`com.google.android.datatransport`) for anonymous ML Kit SDK diagnostics. Declaring this accurately avoids automated Play Data Safety discrepancies.

| Question | Answer |
| :--- | :--- |
| Does your app collect or share any of the required user data types? | **Yes** |
| Is all of the user data collected by your app encrypted in transit? | **Yes** |
| Do you provide a way for users to request that their data is deleted? | **Not applicable** (no user account or server-stored personal data) |
| **Data Type 1 — App info and performance → Diagnostics** | **Collected: Yes** • **Shared: No** • Processed ephemerally: No • Required (cannot opt out): Yes • Purpose: **Analytics, App functionality** (ML Kit SDK diagnostics) |
| **Data Type 2 — Device or other IDs** | **Collected: Yes** • **Shared: No** • Required: Yes • Purpose: **Analytics, App functionality** (ML Kit per-installation diagnostic ID) |
| **Photos and videos / Files and docs / Messages / Personal info / Location** | **Not collected, Not shared** (100% local on-device processing) |

---

## 2. Photo & Video Permissions (`READ_MEDIA_IMAGES`) Declaration

- **Permission:** `android.permission.READ_MEDIA_IMAGES` (we do **not** request `READ_MEDIA_VIDEO` or `MANAGE_EXTERNAL_STORAGE` in the `play` flavor).
- **Core Functionality Justification (copy-paste):**
  > PocketRAG's core and primary purpose is private, 100% offline semantic search and receipt/screenshot OCR across the user's entire local photo library. Unlike apps that pick a single image to upload or share, PocketRAG must scan, index, and keep synchronized thousands of local photos and screenshots via `MediaStore` so the user can search them offline using natural language and find visually similar photos. The Android Photo Picker cannot satisfy this core use case because it only grants one-time access to manually selected items and cannot index or synchronize an entire gallery.
- **Required Video Demo (30–60s unlisted YouTube link):**
  1. Launch PocketRAG → tap **Allow Photos** in onboarding → grant `READ_MEDIA_IMAGES`.
  2. Show background indexing progress and the resulting offline item count.
  3. Search *"beach"* or *"receipt"* → display instant semantic matches from the user's gallery → open a photo and tap **Similar** to show full-library visual search.

---

## 3. Foreground Service (`FOREGROUND_SERVICE_DATA_SYNC`) Declaration

- **Foreground Service Type:** `dataSync` (`androidx.work.impl.foreground.SystemForegroundService`, used by `IndexingWorker` and `ModelDownloadWorker`).
- **Justification (copy-paste):**
  > PocketRAG runs two user-initiated long-running local data tasks that must complete reliably even when the user switches apps or locks the screen: (1) locally indexing thousands of photos, OCR screenshots, and PDF documents into an on-device vector database with per-item durability, and (2) downloading large open-weight `.litertlm` AI model files (~370 MB – 2.41 GB) with HTTP Range resume. Both display an ongoing silent progress notification with explicit user controls (Pause/Resume for indexing, Cancel for downloads).
- **Required Video Demo (30–45s unlisted YouTube link):**
  1. Start a model download or re-index → pull down the Android notification shade showing the live foreground progress notification (`"PocketRAG indexing in background"` / `"Downloading EmbeddingGemma 2"`).
  2. Return to the Home screen (app backgrounded) to demonstrate continuous progress, then tap **Pause** / **Cancel** from the notification.

---

## 4. AI-Generated Content Declaration

- **Does your app contain AI-generated content features?** **Yes** (optional local multimodal Q&A powered by on-device **Gemma 4 E2B** via Google AI Edge LiteRT-LM).
- **Safety & Moderation Controls:**
  - Grounded strictly in user-selected local photos and documents (top 5 search results).
  - System instruction enforces the **Gemma Prohibited Use Policy** (refuses illegal, hateful, harassing, sexually explicit, violent, self-harm, or malicious content).
  - Every generated answer displays an AI accuracy disclaimer and an inline **Report** button opening an in-app reporting dialog (`Inaccurate`, `Harmful/offensive`, `Wrong citation`, `Other`) with immediate **Hide response** control.
  - Full Gemma Terms & Prohibited Use Policy notice displayed both before the first model download and permanently in *Settings → About, Privacy & Legal*.

---

## 5. App Access (Reviewer Instructions)

- **All functionality is available without special access / login:** **Yes** (no account, sign-in, or API key required).
- **Reviewer Note (optional helpful note in Play Console):**
  > No login or Hugging Face token is required. On first launch, tap "Allow Photos", then tap "Download" on EmbeddingGemma 2 (~370 MB) and accept the Gemma Terms notice. Once downloaded, PocketRAG automatically indexes local photos for offline semantic search. To test AI Q&A, optionally download Gemma 4 E2B (~2.41 GB) in Settings or onboarding, run any search, tap "Ask AI about these results", and ask a question (each response includes clickable citations and an inline Report button).

---

## 6. Other App Content Declarations

- **Ads:** No, my app does not contain ads.
- **Target Audience:** Ages **13+** (or **16+ / 18+** to avoid Families Policy obligations for generative AI). Do **not** select under-13 children.
- **Content Rating (IARC):** Complete questionnaire truthfully (unrestricted user-prompted on-device generative AI typically receives Teen / PEGI 12–16 rating).
- **News / COVID-19 / Health / Financial / Government:** No.
