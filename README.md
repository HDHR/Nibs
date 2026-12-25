# Nibs

Forward **Honest** card (`com.honestbank.android`) Android transaction notifications to your own **private Telegram bot** — built so you can keep Honest on an older/spare Android phone while tracking transactions from **iOS or desktop**.

As extra built-in tools on Android, Nibs also keeps a date-grouped local history where you can multi-select transactions and copy their combined total or itemized breakdown in one tap (handy when splitting shared card spending).

## Why I built this

Honest's app is Android-only, while my daily phone is an iPhone. Nibs runs quietly on my Android phone, watches **only** Honest transaction notifications, and forwards them over HTTPS to a tiny self-hosted **Rust + Docker** server that posts straight to my private Telegram chat. On Telegram, I can tap **Include / Selected** on transactions and get an instant copy-ready sum without touching the Android phone.

## Features

### Primary: Android → Private Telegram Bot
- Automatically captures successful Honest notifications (`Transaksi Rp... sukses.` and `Transaksi internasional Rp... sukses.`) via `NotificationListenerService`.
- Forwards new transactions over HTTPS via `WorkManager` (only when you enable the bridge — no background polling, no foreground service, retries automatically when back online).
- Self-hosted **Rust + Docker** server ([`server/`](server/README.md)) publishes a prebuilt image to GHCR (`ghcr.io/hdhr/nibs-server:latest`) and runs a private Telegram bot via **long-polling** locked strictly to your `ALLOWED_CHAT_ID`.
- Interactive summing right inside Telegram:
  - Tap **⬜ Include / ✅ Selected** on any alert message or inside `/recent [N]`.
  - Run `/total` or `/sum` for a `<pre>` breakdown and combined total with one-tap **Copy total** and **Copy list** buttons.
  - `/clear` to reset selection, `/help` for the command list (auto-registered on startup).

### Built-in Android Tools
- Clean native Material 3 transaction history grouped by local date (`Today`, `Yesterday`, `22 Dec 2026`) with per-date subtotals and **Select all / Clear**.
- Multi-select rows across any dates and tap **Copy** to copy the total (`Rp996.121` or `996121`) or copy an itemized breakdown list.
- Swipe end-to-start to remove an entry with **Undo** (soft-delete tombstones prevent shade notifications from reappearing on reconnect).
- Add manual transactions via `+` (with an unchecked **Send to Telegram** checkbox shown only when the bridge is enabled and configured).
- Inspect up to 50 unmatched Honest alerts in **Settings** (useful for reporting new notification formats).
- Opt-in GitHub Releases update check: asks once on first launch whether to check for updates (choose **Not now** to stay offline). When a newer release exists, it opens the GitHub release page in your browser — no in-app installer or `REQUEST_INSTALL_PACKAGES` permission.

## Quick Start

### 1. Deploy the Telegram server (optional, recommended)

Full guide in [`server/README.md`](server/README.md). Quick overview:

```bash
cd server
cp .env.example .env   # set TELEGRAM_BOT_TOKEN, ALLOWED_CHAT_ID, INGEST_TOKEN (openssl rand -hex 32)
chmod 600 .env
docker compose pull
docker compose up -d
```

Put HTTPS in front of `127.0.0.1:8080` (e.g., Caddy, nginx, Traefik, or Cloudflare Tunnel).

### 2. Install & configure the Android app

1. Download the latest signed APK from [**GitHub Releases**](https://github.com/HDHR/Nibs/releases/latest) and install it.
2. On **Android 13+**, sideloaded apps need restricted settings allowed before granting Notification Access:
   **Settings → Apps → Nibs → ⋮ → Allow restricted settings**
3. Grant **Notification access** to Nibs (and set battery usage to **Unrestricted** if alerts ever stop arriving).
4. Choose whether to enable **Check for updates** on first launch (always changeable in **Settings → App updates**).
5. *(Optional)* Open **Settings → Telegram bridge**, toggle it on, enter your HTTPS **Server URL** and `INGEST_TOKEN`, tap **Save**, and tap **Test**.

## Privacy & Security

- **Local-first by default:** Both the Telegram bridge and update checks are **off** unless you opt in. Although `android.permission.INTERNET` is declared so those opt-in features work from a single APK, Nibs makes **zero network requests** while both are disabled.
- **HTTPS-only:** `android:usesCleartextTraffic="false"` is enforced in the manifest (verified by CI), and `BridgeUrlValidator` rejects non-`https://` URLs and embedded credentials.
- **No bot token on Android:** Only your shared `INGEST_TOKEN` is stored on-device, encrypted with Android Keystore AES-256-GCM. `TELEGRAM_BOT_TOKEN` stays exclusively in `.env` on your VPS.
- **Strict package filtering:** Only notifications from `com.honestbank.android` are inspected; notifications from other apps are ignored before extras are read.
- **No automatic backups:** `android:allowBackup="false"` with backup/transfer rules excluding the database and preferences.
- **Service protection:** `HonestNotificationListenerService` is guarded by `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE`.
- **No in-app APK installer:** Update checks only open `https://github.com/HDHR/Nibs/releases/...` in your browser/GitHub app.

## Local Build & Tests

Requires JDK 17+ (built with JDK 21) and Android SDK platform 35 (`compileSdk = 35`, `minSdk = 26`), plus Rust (`cargo`) for the server.

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
cargo test --locked --manifest-path server/Cargo.toml
```

For an unsigned local R8 release compilation check:

```bash
REQUIRE_RELEASE_SIGNING=false ./gradlew :app:assembleRelease
```

## Forking & Signed Releases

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
4. Bump `versionCode` and `versionName` in `app/build.gradle.kts`, push `main`, then push a matching version tag (e.g., `git tag -a v0.3.0 -m "Nibs v0.3.0" && git push origin v0.3.0`) or trigger **Release APK** manually via `workflow_dispatch`.
