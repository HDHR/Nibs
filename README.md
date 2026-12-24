# Nibs

Native Android (Kotlin + Jetpack Compose + Material 3 + Room) app that reads **Honest** card (`com.honestbank.android`) transaction notifications, groups them by date, and lets you multi-select transactions to copy their combined total (or itemized breakdown) for sharing. Includes an optional, self-hosted **Rust + Docker** Telegram bridge ([`server/README.md`](server/README.md)) for viewing and summing transactions from iOS or desktop.

## Features

- Captures successful Honest card transaction alerts (`Transaksi Rp... sukses.` and `Transaksi internasional Rp... sukses.`) automatically via `NotificationListenerService`.
- Scans already-visible Honest notifications when the listener connects, skips group summaries, and deduplicates re-posts/duplicates inside a 60-second window.
- Groups transactions by local date (`Today`, `Yesterday`, `22 Dec 2026`) with per-date subtotals and **Select all / Clear** toggles.
- Tap rows across any dates to select and copy the live total (`Rp996.121` or `996121`) or an itemized breakdown list.
- Swipe end-to-start to remove an entry with **Undo** (uses soft-delete tombstones so shade notifications do not reappear on reconnect).
- Add manual transactions via `+` (with an optional **Send to Telegram** checkbox shown only when the bridge is enabled and configured).
- Inspect up to 50 unmatched Honest alerts in **Settings**.
- Optional **Telegram bridge** (off by default) that forwards new transactions over HTTPS via `WorkManager` to your own VPS running [`server/`](server/README.md), where a private long-polling Telegram bot offers inline selection and summing (`/recent`, `/total`, `/sum`, `/clear`).

## Privacy & Security

- **Local-first by default:** The Telegram bridge is **disabled out of the box**. Although `android.permission.INTERNET` is declared so opt-in forwarding works from a single APK, Nibs makes **zero network requests** while the bridge is off.
- **HTTPS-only:** `android:usesCleartextTraffic="false"` is enforced in the manifest (verified in CI), and `BridgeUrlValidator` rejects non-`https://` URLs and embedded credentials.
- **No bot token on Android:** Only your shared `INGEST_TOKEN` is saved on-device, encrypted with Android Keystore AES-256-GCM. `TELEGRAM_BOT_TOKEN` stays exclusively in `.env` on your VPS.
- `android:allowBackup="false"` with backup/transfer rules excluding the database and preferences.
- Strictly filters `com.honestbank.android` before reading notification extras; notifications from other apps are never inspected or stored.
- `HonestNotificationListenerService` is guarded with `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE`.

## Android Setup Note (Android 13+)

After installing a sideloaded APK from GitHub Releases, Android may block Notification Access until you allow restricted settings:

**Settings → Apps → Nibs → ⋮ → Allow restricted settings**

Then enable Nibs under **Notification access** (and set battery usage to **Unrestricted** if alerts ever stop arriving).

## Optional Telegram VPS Bridge

See [`server/README.md`](server/README.md) to deploy the self-hosted Rust + Docker server on your VPS and link it in **Nibs → Settings → Telegram bridge**.

## Local Build & Tests

Requires JDK 17+ (built with JDK 21) and Android SDK platform 35 (`compileSdk = 35`, `minSdk = 26`).

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
cargo test --locked --manifest-path server/Cargo.toml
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
   *(For PKCS12 keystores, `KEY_PASSWORD` should match `KEYSTORE_PASSWORD`.)*
2. Base64-encode it onto a single line:
   - macOS: `base64 -i nibs-release.jks | tr -d '\n' | pbcopy`
   - Linux: `base64 -w 0 nibs-release.jks`
   - Windows (PowerShell): `[Convert]::ToBase64String([IO.File]::ReadAllBytes("nibs-release.jks")) | Set-Clipboard`
3. Add 4 repository secrets under **Settings → Secrets and variables → Actions**:
   - `KEYSTORE_BASE64`
   - `KEYSTORE_PASSWORD`
   - `KEY_ALIAS`
   - `KEY_PASSWORD`
4. Bump `versionCode` and `versionName` in `app/build.gradle.kts`, push `main`, then push a matching version tag (for example `git tag -a v0.2.0 -m "Nibs v0.2.0" && git push origin v0.2.0`) or trigger **Release APK** manually via `workflow_dispatch`.
