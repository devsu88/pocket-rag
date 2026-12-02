# PocketRAG — Google Play Publishing Checklist & Release Runbook

## 1. Prerequisites & GitHub Pages Privacy Policy
1. Push the repository to GitHub (`https://github.com/devsu88/pocket-rag`).
2. Enable **GitHub Pages** in repository **Settings → Pages**:
   - Source: **Deploy from a branch**
   - Branch: `main`, Folder: `/docs`
3. Verify live HTTPS reachability of:
   - `https://devsu88.github.io/pocket-rag/privacy-policy.html`

---

## 2. Generate Your Upload Keystore (One-Time, NEVER Commit!)
Create an upload keystore outside the repository (e.g., `~/.android-keys/`):

```bash
mkdir -p ~/.android-keys
keytool -genkeypair -v \
  -keystore ~/.android-keys/pocketrag-upload.jks \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -alias pocketrag-upload
```

Back up `~/.android-keys/pocketrag-upload.jks` and its passwords in an encrypted password manager / offline vault.

Create a **gitignored** `keystore.properties` in the project root (`<project-root>/keystore.properties`):

```properties
storeFile=/absolute/path/to/.android-keys/pocketrag-upload.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=pocketrag-upload
keyPassword=YOUR_KEY_PASSWORD
```

*(Alternatively, export `POCKETRAG_KEYSTORE_PATH`, `POCKETRAG_KEYSTORE_PASSWORD`, `POCKETRAG_KEY_ALIAS`, and `POCKETRAG_KEY_PASSWORD` in CI.)*

---

## 3. Build & Verify Signed Play Store Bundle (AAB)

```bash
# 1. Run full unit tests + debug/release lint
make check

# 2. Build signed Play Store App Bundle (playRelease)
make release-bundle
```

Verify the generated artifacts:
- **App Bundle to upload:** `app/build/outputs/bundle/playRelease/app-play-release.aab`
- **R8 Deobfuscation Mapping (upload in Play Console → App bundle explorer):** `app/build/outputs/mapping/playRelease/mapping.txt`
- **Native Debug Symbols:** Automatically embedded in the AAB when present (`ndk.debugSymbolLevel = "SYMBOL_TABLE"`; a separate `native-debug-symbols.zip` is only emitted if custom C/C++ NDK code is added).

### Verify Release Manifest & 16 KB Page Alignment
Confirm `playRelease` contains **NO `MANAGE_EXTERNAL_STORAGE`**, targets `API 36`, and all `.so` libraries remain `0x4000` (16 KB) aligned:

```bash
grep -E "targetSdkVersion|MANAGE_EXTERNAL_STORAGE|allowBackup|networkSecurityConfig|dataExtractionRules" \
  app/build/intermediates/merged_manifest/playRelease/processPlayReleaseMainManifest/AndroidManifest.xml
```

### Local Device Test from the Actual AAB (`bundletool`)
```bash
bundletool build-apks \
  --bundle=app/build/outputs/bundle/playRelease/app-play-release.aab \
  --output=/tmp/pocketrag-play-release.apks \
  --connected-device \
  --ks=~/.android-keys/pocketrag-upload.jks \
  --ks-key-alias=pocketrag-upload

bundletool install-apks --apks=/tmp/pocketrag-play-release.apks
```

---

## 4. Google Play Console Setup & Submission

1. **Create App:**
   - App name: `PocketRAG: Offline AI Search`
   - Default language: English (United States) *(add Italian `it-IT` localization if desired)*
   - App or game: **App** • Free or paid: **Free**
   - Enroll in **Play App Signing** (recommended & required for AAB).
2. **Store Listing:** Copy text from [`STORE_LISTING.md`](STORE_LISTING.md) and upload Phase 2 visual assets per [`VISUAL_ASSETS_GUIDE.md`](VISUAL_ASSETS_GUIDE.md).
3. **App Content & Policy Forms:** Fill every declaration using [`PLAY_CONSOLE_DECLARATIONS.md`](PLAY_CONSOLE_DECLARATIONS.md):
   - Privacy Policy URL (`https://devsu88.github.io/pocket-rag/privacy-policy.html`)
   - Data Safety Form (including ML Kit SDK diagnostics)
   - Photo & Video Permissions (`READ_MEDIA_IMAGES`) Declaration + demo video
   - Foreground Service (`FOREGROUND_SERVICE_DATA_SYNC`) Declaration + demo video
   - AI-Generated Content Declaration
   - App Access (reviewer instructions — no login needed)
   - Content Rating (IARC), Target Audience (13+/16+), Ads = No
4. **Testing & Rollout Tracks:**
   - **Internal Testing:** Upload `app-play-release.aab` + `mapping.txt` + `native-debug-symbols.zip`, install from Play Store on Pixel 7 Pro, test cold-start download → index → search → RAG Q&A → Report dialog.
   - **Closed Testing:** *(Mandatory for personal Play Developer accounts created after Nov 13, 2023)* Invite ≥ 12 testers opted in continuously for **14 days**.
   - **Production Staged Rollout:** Promote to Production at **10% → 25% → 50% → 100%**, monitoring Android Vitals (crash rate, ANR rate, OOM metrics across 6 GB / 8 GB / 12 GB devices).
