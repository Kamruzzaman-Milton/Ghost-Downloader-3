# Ghost Downloader (Android)

Multi-threaded Android download manager built with Kotlin, Jetpack Compose, Material 3, Room, and OkHttp, preserving the core download engine and feature packs of Ghost Downloader 3.

## Features

- **Multi-Threaded Range Engine**: Splits supported HTTP/HTTPS files across 1–64 concurrent workers writing directly to disk offsets with `.ghd` sidecar resume state, dynamic work-stealing, and global bandwidth throttling.
- **Feature Packs & Smart Parsers**:
  - **Wrapped Links**: Decodes `thunder://`, `flashget://`, and `qqdl://` URIs.
  - **GitHub Mirror Acceleration**: Benchmarks mirror latency (`ghfast.top`, `gh-proxy.com`, direct) with automatic fallback.
  - **ArXiv**: Extracts paper title and offers PDF, LaTeX source `.tar.gz`, and BibTeX downloads.
  - **HuggingFace**: Queries repository/dataset/space file trees with optional Bearer token & mirror host.
  - **HLS / M3U8**: Parses master/media playlists, selects stream quality, supports VOD & live stream recording, and decrypts `AES-128` segments.
  - **Batch URL Expansion**: Supports `[start-end]`, `[start-end:step]`, `[a-z]`, and `{a,b,c}` templates.
- **Quetta & Browser External Downloader Integration**: Declares `CaptureActivity` with `android:priority="1000"`, `http`/`https`/`file`/`content` schemes, `android:host="*"`, and `*/*` MIME matching so browsers using `PackageManager` (`GET_RESOLVED_FILTER`) recognize Ghost Downloader as an external downloader.
- **Checksum Verification & Task Tools**: Supports `MD5`, `SHA-1`, `SHA-256`, `SHA-512` verification, live chunk progress inspection, and URL/header relinking without losing downloaded progress.

## License

Distributed under the GPL v3.0 License. See `LICENSE` for details.
