# Nibs

Offline-only native Android (Kotlin + Jetpack Compose + Material 3 + Room) app that reads **Honest** card (`com.honestbank.android`) transaction notifications, groups them by date, and lets you multi-select transactions to copy their combined total (or itemized breakdown) for sharing.

## Features

- Captures successful Honest card transaction alerts (`Transaksi Rp... sukses.`) automatically via `NotificationListenerService`.
- Scans already-visible Honest notifications when the listener connects, skips group summaries, and deduplicates re-posts/duplicates inside a 60-second window.
- Groups transactions by local date (`Today`, `Yesterday`, `22 Dec 2026`) with per-date subtotals and **Select all / Clear** toggles.
- Tap rows across any dates to select and copy the live total (`Rp996.121` or `996121`) or an itemized breakdown list.
- Swipe end-to-start to remove an entry with **Undo** (uses soft-delete tombstones so shade notifications do not reappear on reconnect).
- Add manual transactions via `+` and inspect up to 50 unmatched Honest alerts in **Settings**.

## Privacy & Security

- Zero `INTERNET` permission declared — transaction data never leaves your phone.
- `android:allowBackup="false"` with backup/transfer rules excluding the database and preferences.
- Strictly filters `com.honestbank.android` before reading notification extras; notifications from other apps are never inspected or stored.
- `HonestNotificationListenerService` is guarded with `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE`.

## Local Build & Tests

Requires JDK 17+ (built with JDK 21) and Android SDK platform 35 (`compileSdk = 35`, `minSdk = 26`).

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

For an unsigned local R8 release compilation check:

```bash
REQUIRE_RELEASE_SIGNING=false ./gradlew :app:assembleRelease
```

## Signed GitHub Releases

`.github/workflows/release.yml` is the sole publisher of `v*` releases and never falls back to a debug keystore (preventing signature mismatches that would wipe local history on update).

1. Generate a persistent PKCS12 keystore outside the repository (and back it up safely):
   ```bash
   keytool -genkeypair -v \
     -keystore nibs-release.jks \
     -storetype PKCS12 \
     -alias nibs \
     -keyalg RSA \
     -keysize 2048 \
     -validity 10000
   ```
2. Base64-encode it onto a single line:
   - macOS: `base64 -i nibs-release.jks | tr -d '\n' | pbcopy`
   - Linux: `base64 -w 0 nibs-release.jks`
   - Windows (PowerShell): `[Convert]::ToBase64String([IO.File]::ReadAllBytes("nibs-release.jks")) | Set-Clipboard`
3. Add 4 repository secrets under **Settings → Secrets and variables → Actions**:
   - `KEYSTORE_BASE64`
   - `KEYSTORE_PASSWORD`
   - `KEY_ALIAS`
   - `KEY_PASSWORD`
4. Push a version tag (for example `git tag -a v0.1.0 -m "Nibs v0.1.0" && git push origin v0.1.0`) or trigger **Release APK** manually via `workflow_dispatch`.
