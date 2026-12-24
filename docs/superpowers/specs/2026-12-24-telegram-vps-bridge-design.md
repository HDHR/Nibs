# Nibs Telegram VPS Bridge — Design Document

**Date:** 2026-12-24  
**Repository:** `HDHR/Nibs`  
**Status:** Draft (pending user approval)

## Intent & Why

Honest Card (`com.honestbank.android`) only runs on Android, while the user's primary phone is an iPhone. After testing Nibs `v0.1.1`, the user wants **interactive summing in a private Telegram bot on iPhone** with:
- A **single Nibs Android APK** (forwarding strictly **opt-in**, off by default).
- **Zero battery drain from Android polling** (Android only wakes briefly when a new Honest transaction arrives).
- A **self-hosted Docker-based Rust server** running on the user's own VPS (full data ownership, tiny memory/CPU footprint, no third-party SaaS relay).

## Goals

1. Keep Nibs Android as a single APK with **opt-in** forwarding to the user's VPS (zero network calls while disabled).
2. Store the VPS URL and shared ingest token securely on Android (token encrypted via Android Keystore AES-256-GCM, excluded from backups).
3. Forward newly captured, deduplicated Honest transactions reliably via an offline-safe outbox (`pending_forwards`) retried by `WorkManager` when connectivity returns.
4. Provide a small, low-resource **Rust + Docker** server (`server/`) on the user's VPS that:
   - Accepts authenticated HTTPS-proxied transaction ingestion (`POST /api/v1/transactions`) and test pings (`POST /api/v1/test`).
   - Deduplicates retries idempotently in SQLite so retries never post duplicate Telegram messages.
   - Connects to Telegram via **long-polling (`getUpdates`)** (no public Telegram webhook port needed) and restricts all commands/callbacks strictly to `ALLOWED_CHAT_ID`.
   - Supports **interactive selection and summing** directly in Telegram on iPhone (per-message inline toggle button, `/recent`, `/total`, `/clear`, `/help`).
5. Preserve existing offline Nibs Android functionality completely, migrating Room cleanly from schema `v1` to `v2` without losing saved history.

## Non-Goals (v0.2.0)

- Multi-user accounts, friend profiles, or shared group chats (single private `ALLOWED_CHAT_ID` only).
- Two-way sync of deletes or selection state between Android and Telegram (VPS bot tracks its own selection for iPhone summing; Android keeps its own local selection).
- Native iOS app, Telegram Mini App, or web dashboard.
- Auto-provisioning TLS certificates or reverse proxies inside the Rust binary (terminated by user's existing VPS proxy such as Caddy/nginx/Traefik/Cloudflare Tunnel).
- Automated deployment to the VPS or GHCR image publishing (user runs `docker compose up -d --build` on their VPS).

## Anti-Goals

- Continuous background polling on Android (drains battery, requires persistent foreground service).
- Placing the **Telegram Bot Token** on the Android device (stays exclusively on the VPS in `.env`).
- Allowing cleartext `http://` traffic from Android (`usesCleartextTraffic="false"` and HTTPS URL validation).
- Forwarding unmatched raw Honest notifications or notifications from any package other than `com.honestbank.android`.
- Responding to or disclosing transaction data to any Telegram chat/user other than `ALLOWED_CHAT_ID`.
- Logging `TELEGRAM_BOT_TOKEN`, `INGEST_TOKEN`, `Authorization` headers, or full Bot API URLs.

## Constraints

- **Android app:** Single `:app` module, `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`, Kotlin `2.0.21`, AGP `8.6.1`, Gradle `8.8`, Room `2.6.1`, KSP `2.0.21-1.0.27` (`ksp.useKSP2=false`). Bump to `versionCode = 3`, `versionName = "0.2.0"`.
- **Android manifest permission model change:** Adding opt-in forwarding introduces `android.permission.INTERNET` (and `WorkManager`'s standard permissions, e.g., `ACCESS_NETWORK_STATE`, `RECEIVE_BOOT_COMPLETED`, `WAKE_LOCK`, `FOREGROUND_SERVICE`). `android:usesCleartextTraffic="false"` and `android:allowBackup="false"` remain enforced. `release.yml`'s manifest check must be updated from "ban `INTERNET`" to "assert `usesCleartextTraffic="false"` and verify permissions match the explicit allowlist".
- **VPS toolchain:** Rust (`rustc`/`cargo`, `1.100.0` available in VM; Dockerfile pins `rust:1-slim` or `rust:1.85-slim` — Agent call: use `rust:1-bookworm` or `rust:1-slim-bookworm` matching Cargo edition 2021 for broad stability), SQLite via `rusqlite` `bundled` feature, TLS via `rustls` (zero OpenSSL dynamic linking issues), Docker + Docker Compose v2.
- **Persistent signing:** Release APK continues to be published solely by `.github/workflows/release.yml` using the user's existing 4 GitHub Actions signing secrets so `v0.2.0` updates in place over `v0.1.1`.

## Approaches Considered

1. **Single Nibs APK (opt-in) + self-hosted Rust Docker server with Telegram long-polling (Chosen)**
   - Android makes a single HTTPS `POST` per transaction via `WorkManager` (~0% battery drain, no foreground service).
   - Rust server uses `axum` + `tokio` + `rusqlite (bundled)` + `reqwest (rustls)` (~10–20 MB container runtime, low RAM idle) with Telegram `getUpdates` long-polling so Telegram needs no public webhook URL.
   - Bot token never leaves the VPS.
   - *Picked by user.*
2. **Cloudflare Worker + D1 webhook**
   - Free tier and zero VPS maintenance, but user prefers self-hosting on their own VPS in Rust with Docker.
   - Not picked.
3. **Serverless Android-only (`getUpdates` polling)**
   - Continuous battery drain, persistent foreground notification, stops responding when Android sleeps.
   - Not picked.
4. **Two Android APK flavors (`offline` + `telegram`)**
   - Keeps one APK strictly without `INTERNET`, but user explicitly requested a single APK with opt-in toggle.
   - Not picked.

## Decided Design

### 1. Rust Server (`server/`)

#### Layout
- `server/Cargo.toml`, `server/Cargo.lock`
- `server/src/main.rs` — config loading, SQLite init, spawns Telegram polling task alongside Axum HTTP server with graceful SIGTERM/SIGINT shutdown.
- `server/src/config.rs` — env config validation (fails fast if required vars missing or invalid).
- `server/src/db.rs` — SQLite schema (`transactions`, `bot_state`), WAL mode, idempotent insert, selection toggles, recent query, selected summary query, `last_update_id` persistence.
- `server/src/format.rs` — pure IDR dot grouping (`Rp996.121`), date header formatting (`Today`, `Yesterday`, `22 Dec 2026` in `DISPLAY_TIMEZONE`), transaction alert text, `/total` copy-ready breakdown text.
- `server/src/api.rs` — Axum router (`GET /healthz`, `POST /api/v1/transactions`, `POST /api/v1/test`), constant-time Bearer auth middleware, 16 KB body limit, field validation.
- `server/src/telegram.rs` — minimal Telegram Bot API client over `reqwest` (`rustls-tls`) covering `getUpdates`, `sendMessage`, `editMessageReplyMarkup`, `editMessageText`, `answerCallbackQuery` (no heavy bot framework needed, zero token logging).
- `server/src/bot.rs` — command & callback dispatcher (`/start`, `/help`, `/recent [N]`, `/total` or `/sum`, `/clear`, inline callbacks `t:<id>`, `r:<id>`, `sum`, `clear`, `ref`), strictly ignoring any update where `chat.id != ALLOWED_CHAT_ID`.
- `server/Dockerfile` — multi-stage build producing a lean non-root Debian slim container with `ca-certificates` (and `curl` or `/healthz` binary check? Agent call: `wget`/no extra curl bloat — expose healthcheck via Compose or lightweight `--healthcheck` flag in the `nibs-server` binary!).
- `server/compose.yaml`, `server/.env.example`, `server/.dockerignore`, `server/README.md` (includes Caddy HTTPS reverse-proxy snippet + BotFather & `ALLOWED_CHAT_ID` setup).

#### Environment Variables
- `TELEGRAM_BOT_TOKEN` (required) — bot token from `@BotFather`.
- `ALLOWED_CHAT_ID` (required, `i64`) — numeric Telegram chat ID authorized to receive alerts and run commands/callbacks.
- `INGEST_TOKEN` (required, min 16 chars) — shared random secret (`openssl rand -hex 32`) matched with constant-time comparison on `Authorization: Bearer <token>`.
- `DATABASE_PATH` (default: `/data/nibs.db`).
- `BIND_ADDR` (default: `0.0.0.0:8080`).
- `DISPLAY_TIMEZONE` (default: `Asia/Jakarta`) — IANA timezone via `chrono-tz` for date headers & times.

#### HTTP API
- `GET /healthz` → `200 OK` (`ok`), unauthenticated, no DB secrets.
- `POST /api/v1/transactions` (Bearer auth, JSON body ≤ 16 KB):
  ```json
  {
    "idempotencyKey": "550e8400-e29b-41d4-a716-446655440000",
    "merchant": "ShopeePay",
    "amountIdr": 496522,
    "postedAtMillis": 1766565000000,
    "localDate": "2026-12-24"
  }
  ```
  - Validation: `idempotencyKey` non-empty (≤ 128 chars, `[A-Za-z0-9_-]`), `merchant` trimmed non-empty (≤ 200 chars), `amountIdr > 0`, `localDate` valid `yyyy-MM-dd`, `postedAtMillis > 0`.
  - Idempotency: `INSERT OR IGNORE` on `idempotency_key UNIQUE`.
    - If newly inserted: sends Telegram alert to `ALLOWED_CHAT_ID` with inline button `[ ⬜ Include ]` (`callback_data = "t:<row_id>"`), records `telegram_message_id` (if Telegram send succeeds; if Telegram temporarily fails, still returns `202`? Agent call: return `502` or mark `notified = 0` so either retry succeeds — **mark `notified = 0` in SQLite and return `200`** so a background retry tick in the Rust server retries Telegram delivery every 30s without holding Android's outbox hostage, AND never double-inserts!).
    - If already present: returns `200 OK` with `{"status":"duplicate","id":...}` without sending a duplicate Telegram message.
  - Auth failures: constant-time compare returning `401 Unauthorized`.
- `POST /api/v1/test` (Bearer auth): sends `"Nibs bridge connected successfully."` to `ALLOWED_CHAT_ID` and returns `200 OK` (`{"status":"sent"}`), or `502 Bad Gateway` if Telegram rejects the send.

#### SQLite Schema (`server`)
- `transactions`:
  - `id INTEGER PRIMARY KEY AUTOINCREMENT`
  - `idempotency_key TEXT NOT NULL UNIQUE`
  - `merchant TEXT NOT NULL`
  - `amount_idr INTEGER NOT NULL`
  - `posted_at_millis INTEGER NOT NULL`
  - `local_date TEXT NOT NULL`
  - `selected INTEGER NOT NULL DEFAULT 0`
  - `notified INTEGER NOT NULL DEFAULT 0`
  - `telegram_message_id INTEGER`
- `bot_state`:
  - `key TEXT PRIMARY KEY` (stores `last_update_id`)
  - `value TEXT NOT NULL`

#### Telegram Bot UX (iPhone)
- **Strict authorization:** Every `message` and `callback_query` whose `chat.id != ALLOWED_CHAT_ID` is silently dropped. (For `callback_query`, also require `message.chat.id == ALLOWED_CHAT_ID`.)
- **Incoming alert message:**
  ```text
  ✅ ShopeePay
  Rp496.522
  24 Dec 2026 · 15:30
  ```
  Button: `⬜ Include` ↔ `✅ Selected` (`callback_data = "t:<id>"`).
- **Tapping alert button (`t:<id>`):** Flips `selected` in SQLite, edits that message's inline button markup, answers callback with `"<count> selected · Rp<total>"` (or `"No items selected"`).
- **`/recent [N]`** (default `10`, clamped `1..25`): Shows a single clean message listing the latest `N` transactions with one compact inline toggle button per transaction (`⬜ ShopeePay · Rp496.522` ↔ `✅ ShopeePay · Rp496.522`, `callback_data = "r:<id>"`), plus a bottom row `[ Total (Rp...) ]` (`sum`) and `[ Clear ]` (`clear`). Tapping toggles selection and edits the `/recent` message's buttons + bottom total in-place.
- **`/total` (or `/sum`):** Replies with selected items ordered newest date first, newest time first, monospace copy-ready breakdown and total (MarkdownV2/HTML-escaped merchant names so special characters like `&`, `<`, `>`, `_` never break formatting!):
  ```text
  2 selected · Rp996.121

  ShopeePay - Rp496.522
  DANA - Rp499.599
  Total: Rp996.121
  ```
  (Formatted in `<pre>` / `<code>` HTML block so iOS Telegram copies cleanly in one tap!) Buttons: `[ Clear ]` and `[ Refresh ]`.
- **`/clear`:** Sets `selected = 0` for all rows in SQLite and replies `"Cleared selection."` (Agent call: alert message buttons from older messages won't bulk-edit via API rate limits; tapping an old alert button always reads fresh state from SQLite and updates that message accurately).
- **`/help` / `/start`:** Lists `/recent`, `/total`, `/clear`.

---

### 2. Android App Changes (`:app`, `v0.2.0`)

#### Room Migration (`v1` → `v2`)
- Export Room schemas (`exportSchema = true`, `room.schemaLocation` configured via KSP arg so migration `1 -> 2` is tested cleanly!).
- Add `pending_forwards` table:
  - `id: Long` (autoGenerate PK)
  - `transactionId: Long` (FK to `transactions.id`? Agent call: plain indexed `transactionId: Long` with `idempotencyKey: String UNIQUE`, `merchant: String`, `amountIdr: Long`, `postedAtMillis: Long`, `localDate: String`, `attempts: Int = 0`, `lastError: String? = null`, `createdAtMillis: Long` — denormalized snapshot means forwarding survives even if the row is later soft-deleted or edited, and requires zero JOINs in the worker).
- `MIGRATION_1_2` executes `CREATE TABLE IF NOT EXISTS pending_forwards (...)` + unique index on `idempotencyKey`.

#### Secure Credentials (`BridgePreferences` + Android Keystore)
- `data/bridge/SecretCipher.kt` — `KeystoreSecretCipher` using `AndroidKeyStore` AES/GCM/NoPadding (256-bit key alias `nibs_bridge_key`, non-exportable), storing `base64(iv):base64(ciphertext)`. Pure `SecretCipher` interface allows JVM unit tests.
- `data/bridge/BridgePreferences.kt` — `BridgeConfig(enabled: Boolean, serverUrl: String, ingestToken: String)` stored in `nibs_bridge_prefs` (covered by existing `sharedpref` backup exclusion). Exposes `StateFlow<BridgeConfig>`.
- URL validation helper: must parse as `https://` with a non-blank host, no embedded credentials (`userInfo == null`), and normalized without trailing slash.

#### Outbox & `WorkManager` Forwarding
- Dependency: `androidx.work:work-runtime-ktx` (pinned in `libs.versions.toml`).
- `data/bridge/BridgeApiClient.kt` — `HttpBridgeApiClient` using built-in `HttpsURLConnection` (10s connect/read timeouts, `POST`, `Authorization: Bearer <token>`, `Content-Type: application/json`, zero OkHttp/Retrofit bloat, zero token logging). Returns sealed `SendResult`: `Success`, `RetryableError(message)`, `PermanentError(message)` (`401`/`400`/`403` do not infinite-retry; `408`/`429`/`5xx`/IO errors retry with exponential backoff).
- `data/bridge/BridgeForwardWorker.kt` — `CoroutineWorker` draining `pending_forwards` in FIFO order when `config.enabled` and configured:
  - Deletes row from `pending_forwards` on `Success`.
  - Records `attempts + 1` and `lastError` on failure; returns `Result.retry()` for retryable errors, and removes/pauses? (Agent call: keep failed row with `lastError` visible in Settings if `PermanentError`, returning `Result.success()` so WorkManager stops hammering a bad token until the user fixes settings and taps **Retry pending** / **Save**!).
- Triggering:
  - `TransactionRepository.saveCapturedNotification(...)`: inside the existing `withTransaction` block, if a new transaction is inserted **and** `shouldEnqueueForward()` returns `true` (checked from `BridgeConfig.enabled && configured`), inserts a `pending_forwards` row with a new `UUID.randomUUID().toString()`. Then triggers `BridgeSyncScheduler.enqueue()` (`ExistingWorkPolicy.KEEP` + `NetworkType.CONNECTED` constraint).
  - Manual transactions: `AddManualDialog` shows an unchecked `"Send to Telegram"` checkbox **only when** Telegram Bridge is enabled & configured; if checked, `addManualTransaction(..., forwardToBridge = true)` enqueues into `pending_forwards` and triggers the worker.

#### Settings UI (`SettingsSheet.kt`)
- New **Telegram bridge** section (collapsed/compact card inside the single scrollable `LazyColumn`):
  - Toggle: **Forward to VPS bot** (default `false`; displays subtle `"Off — app makes zero network requests"` caption when disabled).
  - When toggled on (or configured):
    - **Server URL** field (`https://nibs.yourdomain.com`), inline HTTPS validation.
    - **Ingest token** masked field with visibility toggle.
    - **Save** button (persists encrypted token + URL, triggers retry if pending items exist).
    - **Test** button (calls `POST /api/v1/test` off the main thread, shows in-sheet snackbar confirmation or error).
    - Sync status line: `All synced`, `<n> pending`, or `<n> failed (last error)` with a small **Retry** button when pending/failed rows exist.
    - Short setup note referencing `server/README.md`.

### Security & Privacy Summary
- Bot token resides **only** on the VPS (`.env`), never on Android.
- Ingest token is encrypted via Android Keystore AES-256-GCM and excluded from Android backups/device transfer.
- `android:usesCleartextTraffic="false"` and strict `https://` URL validation prevent plaintext transmission of transaction data.
- Constant-time Bearer token comparison (`subtle::ConstantTimeEq`) on VPS ingest endpoints.
- Strict `ALLOWED_CHAT_ID` check on every Telegram message and inline callback.
- Zero raw notification bodies or non-Honest app notifications ever leave the phone.
- HTML-escaping of merchant names before rendering Telegram HTML messages prevents formatting injection.
- `server/Dockerfile` runs as non-root user, exposes no database files, and never logs tokens or Authorization headers.

### Verification & Testing
- **Rust server (`server/`):**
  - `cargo test`:
    - IDR formatter & date header formatter (`Today`, `Yesterday`, `22 Dec 2026` in `Asia/Jakarta`).
    - HTML escaping for merchant names (`<Shop & "Co">`).
    - SQLite idempotent insert (duplicate `idempotency_key` returns duplicate without re-inserting), selection toggle, `/recent` ordering & limit, `/total` sum, `/clear`, `last_update_id` persistence, `notified = 0` retry selection.
    - Axum API tests (`tower::ServiceExt`): `GET /healthz` 200, missing/wrong Bearer token 401, invalid payload 400, valid insert 200, duplicate insert 200 duplicate, `/api/v1/test` calls mock sender.
    - Bot dispatcher tests: unauthorized `chat_id` silently ignored on both message and callback_query; `t:<id>`, `r:<id>`, `/recent`, `/total`, `/sum`, `/clear`, `/help` produce expected SQLite state & outgoing Telegram calls.
  - Docker build check: `docker build -t nibs-server:check ./server` (verifies multi-stage build + non-root container builds cleanly).
- **Android (`:app`):**
  - Unit tests (`./gradlew :app:testDebugUnitTest`):
    - URL validator (`https://` accepted, `http://` rejected, trailing slash trimmed, `user:pass@` rejected, blank rejected).
    - `BridgePreferences` with fake `SecretCipher` (encryption called on save, decryption on load, disabled by default).
    - `TransactionRepository` outbox tests (enqueues only when bridge enabled, deduplicated duplicate does NOT enqueue, manual tx enqueues only when `forwardToBridge = true`).
    - `BridgeForwardWorker` core drain logic (pure `BridgeOutboxDrainer` class: deletes on `Success`, increments attempts & retains on `RetryableError`, records `lastError` & stops retry loop on `PermanentError`).
    - Existing 35 tests remain green.
  - Build verification: `./gradlew :app:assembleDebug` + R8 `:app:assembleRelease` check with throwaway keystore + merged manifest permission allowlist check.
- **Release (`v0.2.0`):**
  - Update `.github/workflows/release.yml` manifest check to enforce `usesCleartextTraffic="false"` (or absent) and allowed permissions list instead of banning `INTERNET`.
  - Push `main`, tag `v0.2.0`, verify CI builds and publishes `nibs-0.2.0.apk` signed with the user's persistent keystore.

## Left to the Builder

- Exact Rust crate versions compatible with `rustc 1.100.0` (`axum`, `tokio`, `rusqlite`, `reqwest`, `serde`, `serde_json`, `chrono`, `chrono-tz`, `subtle`, `tower`).
- Exact `androidx.work:work-runtime-ktx` version compatible with AGP `8.6.1`, Kotlin `2.0.21`, and `compileSdk = 35`.
- Exact wording of `/help`, callback toast strings, and Docker `compose.yaml` logging/restart defaults (`restart: unless-stopped`).
- Exact JSON payload parsing in `HttpBridgeApiClient` (manual `org.json.JSONObject`, built into Android — zero extra deps).
