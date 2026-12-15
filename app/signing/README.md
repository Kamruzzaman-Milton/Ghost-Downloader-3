# Persistent Debug Signing Key

## Why this file exists
Google AI Studio preserves `applicationId` when importing a project from GitHub, but it may regenerate the root `debug.keystore.base64` when opening the project under a different Google account. If the signing certificate changes while `applicationId` stays the same, installing an updated APK over an existing install fails with a signature conflict (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`).

Pinning the Base64-encoded keystore in `app/signing/persistent-debug.keystore.base64` and syncing it to `${rootDir}/debug.keystore` and `${rootDir}/debug.keystore.base64` before Gradle build/signing tasks guarantees the signing certificate remains identical across exports, imports, and accounts.

## Restoring an older account's key
If you need to upgrade over an existing installation signed by an earlier Google AI Studio account without uninstalling the app first:
1. Copy the Base64 text from that earlier account's `debug.keystore.base64`.
2. Replace the contents of `app/signing/persistent-debug.keystore.base64` with that Base64 text.
3. Rebuild the project (`./gradlew :app:assembleDebug` or `:app:assembleRelease`); `syncPersistentKeystore` will automatically regenerate `${rootDir}/debug.keystore` and `${rootDir}/debug.keystore.base64` with the restored key.
