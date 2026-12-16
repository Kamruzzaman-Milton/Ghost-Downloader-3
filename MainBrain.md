# MainBrain — Ghost Downloader (Android) & Quetta Extension

## Project Identity & Deliverables
- **App Name**: `Ghost Downloader` (`app_name` in `app/src/main/res/values/strings.xml`, `rootProject.name` in `settings.gradle.kts`, `name` in `metadata.json`).
- **Package / IDs**: `namespace = "com.example"`, `applicationId = "com.aistudio.ghostdownloader.kxmpzq"`.
- **Root Deliverables**:
  - `./Ghost Downloader.apk` (compiled from `:app:assembleDebug`; never leave `app-debug.apk` in root).
  - `./Ghost-Video-Grabber.zip` (packaged Chromium MV3 extension for Quetta Android Browser, sourced from `quetta-extension/`).

## Core Android Architecture
- **Stack**: Kotlin, Jetpack Compose (Material 3, edge-to-edge), Room (`AppDatabase` v2 with `MIGRATION_1_2` tracking `elapsedActiveMs` & `avgSpeedBytesPerSec` / `TaskRepository`), DataStore (`ConfigStore`), OkHttp 4 (pooled clients via `HttpClientFactory`), Kotlin Coroutines & Flow.
- **Application Scope (`GhostApplication.kt`)**:
  - Owns `ConfigStore`, `TaskRepository`, `DownloadEngine`, `LinkProbeCoordinator`, `appScope` (`SupervisorJob + Dispatchers.IO`) for background enqueueing even after popup dismissal, and uncaught crash trace recorder (`last_crash.txt`).
- **Multi-Threaded Download Engine (`engine/DownloadEngine.kt`)**:
  - Concurrent tasks (`maxTaskNum`), per-task chunk workers (`subworkerCount`), dynamic work-stealing (`maxReassignSizeKb`), `.ghd` & `.m3u8.ghd` sidecar resume (including `NonCancellable` flush on pause, single-stream `Range` append resume, and preserving progress on transient `429`/`503`/range failures), global bandwidth limiter, MediaStore `Downloads` export (`FileExportHelper`), and `DownloadForegroundService` (`dataSync`, guarded with `runCatching`, cancelling `monitorJob` on stop/pause).
  - **Zero-Drain Call Cancellation**: Every OkHttp `Call` is tracked in `activeTaskCalls` and cancelled immediately on pause/delete/abort (`executeCancellableCall` + `taskCancelFlags` + `taskLifecycleMutexes` + probe `call.cancel()` after reading headers) so no background sockets drain mobile data after completion or pause.
  - **Speed Boost**: Parallel TCP connections (`Protocol.HTTP_1_1` pool when `autoSpeedUp && subworkerCount > 1`), once-per-session redirect resolution, `Accept-Encoding: identity`, `64 KB` read / `256 KB` buffered write I/O, parallel VOD M3U8 segment batching, and decoupled `350 ms` UI metrics vs `1050 ms` DB persistence.
  - Automatic fallbacks: `Range: bytes=1-1` -> `0-0` -> plain GET; single-stream fallback only when `0` bytes saved on `RangeNotHonoredException`; automatic host `Referer`/`Origin` retry on `403/401`; HLS/M3U8 master quality resolution + `#EXT-X-BYTERANGE` + AES-128 decryption.
- **Feature Packs (`features/LinkParsers.kt`, `BatchUrlExpander.kt`, `M3u8ManifestParser.kt`)**:
  - Direct HTTP/HTTPS/FTP, GitHub mirror racing (`ghfast.top`, `gh-proxy.com`), HuggingFace repo/dataset multi-file selection, ArXiv PDF/TeX/BibTeX pack, HLS/M3U8 VOD & Live recording, Thunder/FlashGet/QQDL decoding, and batch `[01-10]`/`{a,b}` expansion (using direct string scanning for Android ICU safety).

## Quetta External Downloader & Floating Popup
- **Manifest Filters (`.capture.CaptureActivity`)**:
  - `priority="1000"` `ACTION_VIEW` with `DEFAULT`, `BROWSABLE`, `file`/`http`/`https`/`content`, `android:host="*"`, `android:mimeType="*/*"`, plus hostless/extension/`ACTION_SEND`/non-browser-scheme fallbacks and `ghostdownloader://` deep link. Never declare a bare `http`/`https` filter without `mimeType`/`pathPattern` so Quetta does not classify the app as a browser.
- **Seamless Floating Popup (`capture/CaptureActivity.kt`, `CapturePopupCard.kt`) & In-App Sheet (`AddTaskSheet.kt`)**:
  - `CaptureActivity` renders a translucent floating Material 3 dialog directly above Quetta Browser (`Theme.GhostDownloader.Floating`, `taskAffinity=""`, `excludeFromRecents="true"`, `launchMode="singleInstance"`, zero window open/close animation to prevent flicker).
  - Never auto-starts external browser links silently; lets user review, tap **Replace with Copied Link** (supports plain URLs and extension `ghost_bundle` JSON), edit File Name + **Extension** independently (`FileNameAndExtensionEditor`) with one-tap video/mobile extension preset chips (`.MP4`, `.MKV`, `.3GP`, `.WEBM`, `.MOV`, `.AVI`, `.TS`, `.MP3`, `.M4A`, `.APK`, `.ZIP`, `.PDF`), and auto-prefers probe filename extension when unedited suggested names end with non-file TLDs like `.com`.
- **Modern Tasks Dashboard (`TasksScreen.kt`, `TaskComponents.kt`, `TaskDetailSheet.kt`)**:
  - Hero telemetry header with live throughput, 24-sample speed sparkline, Active/Paused/Done/Saved counters, and filter counts.
  - Task cards display a dedicated category + extension tile (`.MP4`, `.APK`, etc.), file type & extension pills, human-readable remaining ETA (`2m 15s left`), active elapsed time, and completed duration + average speed (`Avg X MB/s`).
- **In-App Browser Tab (`ui/screens/BrowserScreen.kt`)**:
  - Secondary WebView tab with live media sniffing (`shouldInterceptRequest` + DOM scan + `CookieManager`) for browsing directly inside Ghost Downloader.

## Quetta Browser Extension (`quetta-extension/` -> `Ghost-Video-Grabber.zip`)
- **MV3 Architecture**: `manifest.json`, `page_hook.js` (`MAIN` world `fetch`/`XHR`/`HTMLMediaElement.play`), `content.js` (DOM scan + page headers), `background.js` (`webRequest` headers/content-type/size estimation), `popup.html`, `popup.js`.
- **Stream Filtering & Size Estimation**:
  - Exclude image assets (`.png`, `.jpg`, `.webp`, `image/*`, `?format=png`, etc.) from ever being tagged as video.
  - Classify `.ts`/`.m4s` segments as `SEGMENT` (`isSegment = true`) even when served with `video/mp4` MIME type, and detect resolution hints (`1920x1080` -> `1080P`, `480p`, etc.).
  - Estimate file size via `Content-Length`, `Content-Range`, `HEAD`/`Range` probe, or M3U8 playlist duration × bitrate.
- **Actions**:
  - One-click **Copy Link** (URL only), **Copy + Headers** (`ghost_bundle` JSON with `Referer`, `Cookie`, `User-Agent`), and **Send to Ghost** (copies bundle + triggers `ghostdownloader://capture?...` to open Ghost Downloader's floating popup directly over Quetta).

## Build & Testing Rules
- All changes must compile cleanly; verify with a single build at the end (no clean builds unless broken; do not run `testDebugUnitTest`).
- Keep `debug.keystore` and `signingConfigs` untouched; R8 minification & resource shrinking enabled in `release`.
- **Persistent Signing & GitHub Hygiene**: `app/signing/persistent-debug.keystore.base64` pins the debug signing key across GitHub exports/imports; `app/build.gradle.kts` (`syncPersistentKeystore`) syncs it to `${rootDir}/debug.keystore` and `${rootDir}/debug.keystore.base64` before build/signing tasks with configuration-cache safety, while `.gitignore` excludes transient `.gradle/`, `**/build/`, `local.properties`, and binary `*.keystore` artifacts.
