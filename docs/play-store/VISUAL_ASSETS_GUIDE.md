# PocketRAG — Visual Assets & Demo Video Guide (Phase 2 Reference)

Visual/icon redesign is scheduled for **Phase 2** (after v1 engineering & R8 release verification). Use this checklist and capture guide when preparing store graphics.

## Required Play Store Graphic Assets
| Asset | Dimensions | Format & Limits | Notes |
| :--- | :--- | :--- | :--- |
| **App Icon (Store)** | `512 × 512 px` | 32-bit PNG, ≤ 1 MB | Full-bleed square (Google Play applies rounded mask automatically). |
| **Feature Graphic** | `1024 × 500 px` | PNG or 24-bit JPEG, ≤ 15 MB | Displayed at top of Play Store listing; keep key text inside central safe zone. |
| **Phone Screenshots** | 4–8 images (`9:16` or `16:9`, 320–3840 px) | PNG or JPEG, ≤ 8 MB each | Use sanitized demo photos/PDFs (zero personal PII or real bank/ID data). |
| **Adaptive Icon (In-App)** | `108 × 108 dp` vector | XML (`background`, `foreground`, `monochrome`) | Add `<monochrome>` layer in Phase 2 for Material You themed icons. |

## Recommended Screenshot Shot List (Sanitized Demo Data)
1. **Instant Semantic Search:** Query *"Beach photos"* showing the hybrid photo grid with similarity percentages and Material 3 SearchBar.
2. **Receipt & Document OCR:** Query an exact invoice code showing OCR screenshot card + PDF card with page badge & highlighted matching terms.
3. **Multimodal AI Q&A:** `RagAssistantBottomSheet` streaming Markdown answer with clickable `[Photo 1]` / `[Doc 1]` citations and Copy/Share/Report toolbar.
4. **Photo Preview + Find Similar:** Full-screen photo preview showing OCR Copy text and the **Similar** visual search action.
5. **100% Offline Privacy & Local Models:** Settings screen showing `EmbeddingGemma 2`, `Gemma 4 E2B`, Matryoshka 128d/256d/512d selector, and local DB dashboard.

## Reproducible Pixel 7 Pro Capture Commands
```bash
# Capture lossless PNG screenshot from connected device
adb exec-out screencap -p > /tmp/screenshot_1.png

# Record MP4 demo video (up to 60s) for Play Console READ_MEDIA_IMAGES / dataSync declarations
adb shell screenrecord --time-limit 45 /sdcard/play_demo.mp4
adb pull /sdcard/play_demo.mp4 /tmp/play_demo.mp4
adb shell rm /sdcard/play_demo.mp4
```
