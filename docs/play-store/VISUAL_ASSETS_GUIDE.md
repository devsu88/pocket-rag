# PocketRAG — Play Store Visual Assets & Demo Video Guide

## Ready-to-Upload Play Store Graphic Assets (`docs/play-store/assets/`)
| Asset | File | Dimensions | Format | Status |
| :--- | :--- | :---: | :--- | :---: |
| **App Icon (Store)** | [`assets/app_icon_512.png`](assets/app_icon_512.png) (vector master: [`app_icon_512.svg`](assets/app_icon_512.svg)) | `512 × 512 px` | 32-bit RGBA PNG (~143 KB, ≤ 1 MB) | ✅ Ready |
| **Feature Graphic** | [`assets/feature_graphic_1024x500.png`](assets/feature_graphic_1024x500.png) (vector master: [`feature_graphic_1024x500.svg`](assets/feature_graphic_1024x500.svg)) | `1024 × 500 px` | 32-bit RGBA PNG (~342 KB, ≤ 15 MB) | ✅ Ready |
| **Adaptive + Monochrome Icon (In-App)** | `app/src/main/res/drawable/ic_launcher_{background,foreground,monochrome}.xml` | `108 × 108 dp` vector | Android Adaptive + Android 13+ Themed Monochrome | ✅ Ready |
| **Phone Screenshots** | Capture 4–8 sanitized PNGs (`1440 × 3120` or `1080 × 2400`) | `9:16` / `16:9` | PNG/JPEG ≤ 8 MB each | Capture with clean demo photos/PDFs |

## Recommended Screenshot Shot List (Use Sanitized Demo Data — Zero Personal PII)
1. **Instant Semantic Search:** Query *"Beach photos"* showing the *Obsidian & Aurora Teal* SearchBar, branded PocketRAG header, and high-contrast photo grid with similarity scores.
2. **Receipt & Document OCR:** Query an exact invoice code showing OCR screenshot badge + PDF card with page badge & highlighted matching terms.
3. **Multimodal AI Q&A:** `RagAssistantBottomSheet` streaming Markdown answer with clickable `[Photo 1]` / `[Doc 1]` citations and Copy/Share/Report toolbar.
4. **Photo Preview + Find Similar:** Full-screen photo preview showing OCR Copy text and the **Similar** visual search action.
5. **100% Offline Engine & Settings:** Settings screen showing the *PocketRAG Offline Engine* hero card, `EmbeddingGemma 2`, `Gemma 4 E2B`, Matryoshka 128d/256d/512d selector, and *Use Wallpaper Dynamic Color* toggle.

## Reproducible Pixel 7 Pro Capture Commands
```bash
# Capture lossless PNG screenshot from connected device
adb exec-out screencap -p > /tmp/screenshot_1.png

# Record MP4 demo video (up to 60s) for Play Console READ_MEDIA_IMAGES / dataSync declarations
adb shell screenrecord --time-limit 45 /sdcard/play_demo.mp4
adb pull /sdcard/play_demo.mp4 /tmp/play_demo.mp4
adb shell rm /sdcard/play_demo.mp4
```
