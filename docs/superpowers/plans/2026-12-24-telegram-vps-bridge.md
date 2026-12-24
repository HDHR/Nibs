# Nibs Telegram VPS Bridge Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add an **opt-in** self-hosted Rust Docker Telegram bot bridge (`server/`) and update the single Nibs Android APK (`v0.2.0`) with Keystore-encrypted credentials, an offline-safe Room outbox, and `WorkManager` retry so the user gets instant alerts and interactive summing in a private Telegram chat on iPhone with ~zero Android battery drain.

**Architecture:** Two cooperating components inside `HDHR/Nibs`:
1. `server/` — compact Rust binary (`axum`, `tokio`, `rusqlite` bundled, `reqwest` `rustls-tls`, `subtle`, `chrono-tz`) packaged in a non-root multi-stage Docker image. Accepts Bearer-authenticated `POST /api/v1/transactions` and `POST /api/v1/test`, persists idempotently in SQLite (WAL), retries failed Telegram sends every 30s internally, and runs Telegram `getUpdates` long-polling locked strictly to `ALLOWED_CHAT_ID`.
2. `:app` (`v0.2.0`, `versionCode = 3`) — single Android APK with **off-by-default** forwarding toggle in Settings, Android Keystore AES-256-GCM token encryption, Room schema `v1 → v2` migration adding `pending_forwards`, `HttpsURLConnection` API client, and `WorkManager` one-shot `NetworkType.CONNECTED` retry drainer.

**Tech Stack:**
- Server: Rust (`rustc 1.100.0` in VM; `rust:1-bookworm` builder → `debian:bookworm-slim` runtime), `axum 0.8`, `tokio 1`, `rusqlite 0.32` (`bundled`), `reqwest 0.12` (`rustls-tls`, `json`, no default OpenSSL), `serde`, `serde_json`, `chrono`, `chrono-tz`, `subtle`, `tower`.
- Android: Existing stack (`Kotlin 2.0.21`, `AGP 8.6.1`, `Gradle 8.8`, `Room 2.6.1`, `KSP 2.0.21-1.0.27` with `ksp.useKSP2=false`, `Compose BOM 2024.10.01`, `JUnit 4.13.2`) + `androidx.work:work-runtime-ktx:2.10.0`.

**Spec:** [docs/superpowers/specs/2026-12-24-telegram-vps-bridge-design.md](../specs/2026-12-24-telegram-vps-bridge-design.md)

## Global Constraints

- Single Android APK (`com.hdhr.nibs`, `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`, `versionCode = 3`, `versionName = "0.2.0"`).
- Forwarding is strictly **opt-in** (default `false`); zero network requests run while disabled.
- Telegram Bot Token lives **only** on the VPS (`.env`), never on Android.
- Android enforces `android:usesCleartextTraffic="false"` and rejects non-`https://` URLs or URLs containing embedded `userInfo`.
- Android Keystore AES-256-GCM encrypts `ingestToken`; `nibs_bridge_prefs` remains excluded from backup/device transfer.
- Only parsed fields (`idempotencyKey`, `merchant`, `amountIdr`, `postedAtMillis`, `localDate`) ever leave Android—never unmatched raw text or non-Honest alerts.
- VPS server locks all Telegram commands & callbacks strictly to `ALLOWED_CHAT_ID`, uses constant-time Bearer auth on `/api/v1/*`, caps JSON bodies at 16 KB, HTML-escapes merchant names, and never logs tokens, Authorization headers, or Bot API URLs.
- Room migrates cleanly `1 -> 2` (`exportSchema = true`) without losing existing `v0.1.1` rows.
- `.github/workflows/release.yml` remains sole publisher of `v*` releases signed with the user's persistent keystore.

## Review Focus

1. **HTML/SQL injection & oversized bodies on VPS:** merchants with `<`, `>`, `&`, `"`, or >200 chars must be HTML-escaped in Telegram output, rejected above 200 chars, and parameterized in SQLite; payloads >16 KB must return `413 Payload Too Large`. (Pinned in Tasks 1 & 3.)
2. **`getUpdates` offset advancement on unauthorized updates:** messages/callbacks from any chat other than `ALLOWED_CHAT_ID` must be silently ignored **and** still advance persisted `last_update_id` so they never loop forever across container restarts. (Pinned in Task 2.)
3. **End-to-end retry idempotency & permanent error stopping:** duplicate `idempotencyKey` retries return `200` duplicate without re-posting to Telegram; Telegram outage during ingest persists `notified = 0` for the 30s internal retry loop; Android stops infinite `WorkManager` retries on `400`/`401`/`403` while displaying `lastError`. (Pinned in Tasks 2, 3 & 6.)
4. **Keystore corruption & Room `v1 → v2` preservation:** `SecretCipher` failures must degrade safely to empty token (disabled state) without crashing launch; `MIGRATION_1_2` creates `pending_forwards` cleanly with unique `idempotencyKey` index while keeping existing `transactions` and `unmatched_notifications`. (Pinned in Task 5.)
5. **Release manifest allowlist & cleartext ban:** `release.yml` must verify `usesCleartextTraffic="false"` (never `"true"`) and validate every `<uses-permission>` against an explicit allowlist. (Pinned in Task 8.)

---

## File Structure

- Server (`server/`):
  - `Cargo.toml`, `Cargo.lock`
  - `src/lib.rs`, `src/main.rs`
  - `src/config.rs` — env var parsing & validation
  - `src/format.rs` — IDR grouping, date headers, HTML escaping, message/breakdown builders
  - `src/db.rs` — SQLite WAL schema, idempotent insert, selections, `/recent`, `/total`, `bot_state`, `notified` retry queue
  - `src/telegram.rs` — `TelegramClient` trait + `ReqwestTelegramClient` (`rustls-tls`)
  - `src/bot.rs` — update dispatcher (`ALLOWED_CHAT_ID` gate, commands, inline callbacks, `retry_unnotified`, polling loop)
  - `src/api.rs` — Axum routes (`/healthz`, `/api/v1/transactions`, `/api/v1/test`), constant-time auth, 16 KB body limit, validation
  - `Dockerfile`, `.dockerignore`, `compose.yaml`, `.env.example`, `README.md`
- Android (`app/`):
  - Modify: `gradle/libs.versions.toml`, `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/proguard-rules.pro`
  - Create: `app/src/main/java/com/hdhr/nibs/data/db/PendingForwardEntity.kt`, `PendingForwardDao.kt`
  - Modify: `app/src/main/java/com/hdhr/nibs/data/db/NibsDatabase.kt` (`version = 2`, `exportSchema = true`, `MIGRATION_1_2`)
  - Create: `app/src/main/java/com/hdhr/nibs/data/bridge/BridgeUrlValidator.kt`, `SecretCipher.kt`, `BridgePreferences.kt`, `BridgeApiClient.kt`, `BridgeOutboxDrainer.kt`, `BridgeForwardWorker.kt`, `BridgeSyncScheduler.kt`
  - Modify: `app/src/main/java/com/hdhr/nibs/data/repo/TransactionRepository.kt`, `app/src/main/java/com/hdhr/nibs/NibsApplication.kt`, `app/src/main/java/com/hdhr/nibs/service/NotificationIngestHandler.kt`
  - Modify: `app/src/main/java/com/hdhr/nibs/ui/MainUiState.kt`, `MainViewModel.kt`, `SettingsSheet.kt`, `AddManualDialog.kt`, `TransactionsScreen.kt`, `MainActivity.kt`
  - Tests: `BridgeUrlValidatorTest.kt`, `BridgePreferencesTest.kt`, `BridgeOutboxDrainerTest.kt`, plus updates to `TransactionRepositoryTest.kt` and `MainViewModelTest.kt`
- CI & Docs:
  - Modify: `.github/workflows/release.yml`, `README.md`
  - Create: `.github/workflows/server.yml`

---

### Task 1: Rust Server Scaffold, Config, Formatters & SQLite Store (TDD)

**Files:**
- Create: `server/Cargo.toml`, `server/src/lib.rs`, `server/src/config.rs`, `server/src/format.rs`, `server/src/db.rs`

**Interfaces:**
- Produces:
  - `Config { telegram_bot_token: String, allowed_chat_id: i64, ingest_token: String, database_path: PathBuf, bind_addr: SocketAddr, display_timezone: chrono_tz::Tz }` + `Config::from_map` / `Config::from_env`
  - `format`: `format_idr(amount_idr: i64) -> String`, `escape_html(input: &str) -> String`, `format_date_label(local_date: &str, today: NaiveDate) -> String`, `format_alert_html(merchant: &str, amount_idr: i64, posted_at_millis: i64, tz: Tz) -> String`, `format_recent_label(merchant: &str, amount_idr: i64, selected: bool) -> String`, `format_total_html(items: &[TransactionRow]) -> String`
  - `db`: `TransactionRow`, `NewTransaction`, `InsertOutcome::{Inserted(TransactionRow), Duplicate(TransactionRow)}`, `Store` (Clone via `Arc<Mutex<Connection>>`) with `open(path: &Path)`, `open_in_memory()`, `insert_transaction(tx: &NewTransaction) -> Result<InsertOutcome>`, `mark_notified(id: i64, telegram_message_id: Option<i64>)`, `list_unnotified(limit: usize)`, `toggle_selected(id: i64) -> Result<Option<TransactionRow>>`, `list_recent(limit: usize)`, `list_selected()`, `selected_summary() -> Result<(usize, i64)>`, `clear_selection()`, `get_last_update_id() -> Result<Option<i64>>`, `set_last_update_id(update_id: i64)`.

- [ ] **Step 1: Create `server/Cargo.toml`, `server/src/lib.rs`, and failing unit tests in `config.rs`, `format.rs`, `db.rs`**
  - Verify `Config::from_map` rejects missing token/chat_id/ingest_token, short `INGEST_TOKEN` (< 16 chars), non-numeric `ALLOWED_CHAT_ID`, invalid `DISPLAY_TIMEZONE`; applies defaults `/data/nibs.db`, `0.0.0.0:8080`, `Asia/Jakarta`.
  - Verify `format_idr(996_121) == "Rp996.121"`, `escape_html("<Shop & \"Co\">")`, `format_date_label` (`Today`, `Yesterday`, `22 Dec 2026`), `format_alert_html` (in `Asia/Jakarta`), `format_total_html` (escaped merchant + `<pre>` breakdown + `Total: Rp...`).
  - Verify `Store::open_in_memory()`: idempotent insert (`Inserted` then `Duplicate`), `toggle_selected`, `selected_summary`, `list_recent` order/clamp, `list_selected` newest-first order, `clear_selection`, `list_unnotified` & `mark_notified`, `last_update_id` round-trip.

- [ ] **Step 2: Run `cargo test` to confirm RED**
  - Run: `cargo test --manifest-path server/Cargo.toml`
  - Expected: FAIL (missing implementations).

- [ ] **Step 3: Implement `config.rs`, `format.rs`, `db.rs`**
  - Enable `PRAGMA journal_mode = WAL; PRAGMA foreign_keys = ON; PRAGMA busy_timeout = 5000;` on file-backed DBs.
  - Use parameterized SQL exclusively.
  - Make `Config` `Debug` impl redact `telegram_bot_token` and `ingest_token`!

- [ ] **Step 4: Run `cargo test` to verify GREEN**
  - Run: `cargo test --manifest-path server/Cargo.toml`
  - Expected: PASS (all Task 1 unit tests green).

- [ ] **Step 5: Commit**
  - Commit: `feat(server): add Rust config, IDR formatters, and SQLite store`.

---

### Task 2: Telegram Client & Interactive Bot Dispatcher (TDD)

**Files:**
- Create: `server/src/telegram.rs`, `server/src/bot.rs`
- Modify: `server/src/lib.rs`

**Interfaces:**
- Consumes: `db::Store`, `format::*`.
- Produces:
  - `InlineButton { text: String, callback_data: String }`, `InlineKeyboard = Vec<Vec<InlineButton>>`
  - `TelegramError`, `#[async_trait] trait TelegramClient: Send + Sync` (or `BoxFuture` / native trait without extra crate): `get_updates(&self, offset: Option<i64>, timeout_secs: u64) -> Result<Vec<Update>>`, `send_message(&self, chat_id: i64, html: &str, keyboard: Option<InlineKeyboard>) -> Result<i64>`, `edit_message_reply_markup(&self, chat_id: i64, message_id: i64, keyboard: InlineKeyboard) -> Result<()>`, `edit_message_text(&self, chat_id: i64, message_id: i64, html: &str, keyboard: Option<InlineKeyboard>) -> Result<()>`, `answer_callback_query(&self, callback_id: &str, text: &str) -> Result<()>`
  - `ReqwestTelegramClient::new(bot_token: String)` (redacts token from errors/Debug, `rustls-tls`, 35s request timeout for 25s long-poll)
  - `BotHandler<C: TelegramClient>` with `handle_update(&self, update: Update)`, `send_transaction_alert(&self, row: &TransactionRow) -> Result<i64>`, `retry_unnotified(&self)`, `send_test_message(&self) -> Result<i64>`, `alert_keyboard(row: &TransactionRow) -> InlineKeyboard`
  - `run_polling_loop(handler, store, shutdown_rx)` and `run_retry_loop(handler, shutdown_rx)` (every 30s).

- [ ] **Step 1: Write failing unit tests in `server/src/bot.rs`**
  - Uses in-memory fake `TelegramClient` recording calls:
    - Unauthorized `chat_id` on `message` (`/total`) and `callback_query` (`t:1`) is ignored (zero outgoing calls) while `last_update_id` still advances in `Store`.
    - `t:<id>` toggles `selected` in `Store`, edits message reply markup (`⬜ Include` ↔ `✅ Selected`), answers callback toast with live count & total.
    - `/recent` defaults to 10, `/recent 50` clamps to 25, `/recent 0` clamps to 1, renders inline toggle button per item + bottom `[ Total Rp... ]` & `[ Clear ]`.
    - `r:<id>` toggles `selected` and edits the `/recent` message in-place with updated checkmark & total button.
    - `/total` and `/sum` send HTML `<pre>` copy block with `[ Clear ]` and `[ Refresh ]`; when empty, send `"No transactions selected."`.
    - `/clear` clears all selections and replies `"Cleared selection."`.
    - `retry_unnotified` delivers `notified = 0` rows and marks them `notified = 1` with `telegram_message_id`.

- [ ] **Step 2: Run `cargo test` to confirm RED**
  - Run: `cargo test --manifest-path server/Cargo.toml`
  - Expected: FAIL.

- [ ] **Step 3: Implement `telegram.rs` and `bot.rs`**
  - Never include `bot_token` or full URL in error strings returned by `ReqwestTelegramClient`.
  - Treat Telegram `"message is not modified"` on `editMessageText`/`editMessageReplyMarkup` as `Ok(())`.
  - Persist `last_update_id = update.update_id + 1` (or store highest seen `update_id` and pass `offset = last + 1`) after processing each update so unauthorized updates never replay.

- [ ] **Step 4: Run `cargo test` to verify GREEN**
  - Run: `cargo test --manifest-path server/Cargo.toml`
  - Expected: PASS.

- [ ] **Step 5: Commit**
  - Commit: `feat(server): add Telegram rustls client and interactive bot dispatcher`.

---

### Task 3: Axum HTTP API & Main Binary (TDD)

**Files:**
- Create: `server/src/api.rs`, `server/src/main.rs`
- Modify: `server/src/lib.rs`

**Interfaces:**
- Consumes: `Config`, `Store`, `BotHandler`, `TelegramClient`.
- Produces: `build_router(state: Arc<AppState<C>>) -> Router` with:
  - `GET /healthz` → `200 OK` `"ok"`
  - `POST /api/v1/transactions` (Bearer auth, 16 KB `DefaultBodyLimit`, validation, idempotent insert, best-effort Telegram alert — persists `notified = 0` if send fails and returns `200`)
  - `POST /api/v1/test` (Bearer auth, sends test alert to `ALLOWED_CHAT_ID`, `200` on success, `502` on Telegram failure)
  - `main.rs` supports `--healthcheck` (HTTP GET `127.0.0.1:<port>/healthz`, exits `0` on `200`, `1` otherwise) and graceful SIGTERM/SIGINT shutdown.

- [ ] **Step 1: Write failing API tests in `server/src/api.rs`**
  - `GET /healthz` returns `200` `"ok"` with no auth.
  - `POST /api/v1/transactions` without Bearer token or with wrong token returns `401`.
  - Invalid JSON, invalid `idempotencyKey` (spaces/slashes/empty), blank/201-char merchant, `amountIdr <= 0`, invalid `localDate`, `postedAtMillis <= 0` return `400`.
  - Payload > 16 KB returns `413`.
  - Valid payload returns `200 {"status":"accepted","id":...}` and calls Telegram `send_message`.
  - Duplicate `idempotencyKey` returns `200 {"status":"duplicate","id":...}` with zero additional Telegram send.
  - When Telegram `send_message` fails during ingest, row stays stored with `notified = 0` and endpoint still returns `200 {"status":"accepted_pending_notify","id":...}`.
  - `POST /api/v1/test` returns `200 {"status":"sent"}` or `502` on Telegram failure.

- [ ] **Step 2: Run `cargo test` to confirm RED**
  - Run: `cargo test --manifest-path server/Cargo.toml`
  - Expected: FAIL.

- [ ] **Step 3: Implement `api.rs` and `main.rs`**
  - Constant-time Bearer token compare via `subtle::ConstantTimeEq` (`token_bytes.ct_eq(expected_bytes)` after checking exact UTF-8 `"Bearer "` prefix; never log header value).
  - Never expose raw internal DB/Telegram error details in HTTP responses.

- [ ] **Step 4: Run `cargo test` and `cargo build --release`**
  - Run: `cargo test --manifest-path server/Cargo.toml && cargo build --release --manifest-path server/Cargo.toml`
  - Expected: PASS and release binary built cleanly.

- [ ] **Step 5: Commit**
  - Commit: `feat(server): add authenticated Axum ingest API and main binary`.

---

### Task 4: Docker Packaging, Compose & VPS Setup Guide

**Files:**
- Create: `server/Dockerfile`, `server/.dockerignore`, `server/compose.yaml`, `server/.env.example`, `server/README.md`

**Interfaces:**
- Produces: Multi-stage non-root Docker image exposing `8080` with `/data` volume and `HEALTHCHECK` using `/usr/local/bin/nibs-server --healthcheck`.

- [ ] **Step 1: Write `Dockerfile`, `.dockerignore`, `compose.yaml`, `.env.example`, and `server/README.md`**
  - `Dockerfile`: `rust:1-bookworm` builder (caches deps via dummy `main.rs`/`lib.rs`, runs `cargo build --release --locked`), copies binary to `debian:bookworm-slim`, installs `ca-certificates`, creates non-root user `nibs` owning `/data`, sets `USER nibs`, `HEALTHCHECK CMD ["/usr/local/bin/nibs-server", "--healthcheck"]`.
  - `compose.yaml`: binds `127.0.0.1:8080:8080` (safe default behind Caddy/nginx/Cloudflare Tunnel on the same VPS), named volume `nibs_data:/data`, `env_file: .env`, `restart: unless-stopped`, `read_only: true` with `tmpfs: /tmp` and writable `/data` volume.
  - `server/README.md`: exact BotFather steps, finding `ALLOWED_CHAT_ID`, generating `INGEST_TOKEN` (`openssl rand -hex 32`), Caddy HTTPS snippet, `docker compose up -d --build`, logs & backup notes.

- [ ] **Step 2: Build and smoke-test Docker image**
  - Run: `docker build -t nibs-server:check ./server`
  - Check image size (`docker images nibs-server:check`) and confirm non-root user (`docker run --rm --entrypoint id nibs-server:check`).
  - Expected: exit `0`, UID != 0.

- [ ] **Step 3: Commit**
  - Commit: `chore(server): add Dockerfile, compose config, and VPS setup guide`.

---

### Task 5: Android Room `v1 → v2` Migration, Outbox & Encrypted Bridge Config (TDD)

**Files:**
- Modify: `gradle/libs.versions.toml`, `app/build.gradle.kts`, `app/src/main/java/com/hdhr/nibs/data/db/NibsDatabase.kt`, `app/src/main/java/com/hdhr/nibs/data/repo/TransactionRepository.kt`
- Create: `app/src/main/java/com/hdhr/nibs/data/db/PendingForwardEntity.kt`, `app/src/main/java/com/hdhr/nibs/data/db/PendingForwardDao.kt`
- Create: `app/src/main/java/com/hdhr/nibs/data/bridge/BridgeUrlValidator.kt`, `SecretCipher.kt`, `BridgePreferences.kt`
- Create: Room exported schema under `app/schemas/` (generated by KSP)
- Test: `app/src/test/java/com/hdhr/nibs/data/bridge/BridgeUrlValidatorTest.kt`, `BridgePreferencesTest.kt`, update `app/src/test/java/com/hdhr/nibs/data/repo/TransactionRepositoryTest.kt`

**Interfaces:**
- Produces:
  - `PendingForwardEntity(id: Long = 0, transactionId: Long, idempotencyKey: String, merchant: String, amountIdr: Long, postedAtMillis: Long, localDate: String, attempts: Int = 0, lastError: String? = null, createdAtMillis: Long)`
  - `PendingForwardDao`: `observePending(): Flow<List<PendingForwardEntity>>`, `listPending(): List<PendingForwardEntity>`, `insert(entity): Long`, `deleteById(id: Long)`, `recordFailure(id: Long, attempts: Int, error: String)`
  - `NibsDatabase`: `version = 2`, `exportSchema = true`, `MIGRATION_1_2`, `pendingForwardDao()`
  - `BridgeUrlValidator.validate(raw: String): Result<String>` (requires `https://`, non-blank host, no `userInfo`, trims trailing `/`)
  - `SecretCipher { fun encrypt(plaintext: String): String; fun decrypt(ciphertext: String): String? }` + `KeystoreSecretCipher` (returns `null` gracefully on Keystore error)
  - `BridgeConfig(enabled: Boolean = false, serverUrl: String = "", ingestToken: String = "")` with `val isConfigured: Boolean`
  - `BridgePreferences { val config: StateFlow<BridgeConfig>; fun save(enabled: Boolean, serverUrl: String, ingestToken: String) }`
  - `TransactionRepository`: optional `shouldEnqueueForward: () -> Boolean = { false }`, `onForwardEnqueued: () -> Unit = {}`, `observePendingForwards()`, `addManualTransaction(..., forwardToBridge: Boolean = false)`, `pendingForwardDao` operations via repository (`listPendingForwards()`, `deletePendingForward(id)`, `recordForwardFailure(id, attempts, error)`).

- [ ] **Step 1: Update `libs.versions.toml` and `app/build.gradle.kts`**
  - Add `work = "2.10.0"` (`androidx.work:work-runtime-ktx`).
  - Bump `versionCode = 3`, `versionName = "0.2.0"`.
  - Add `ksp { arg("room.schemaLocation", "$projectDir/schemas") }`.

- [ ] **Step 2: Write failing tests for URL validator, bridge preferences (with fake cipher & corrupt decrypt), and repository outbox enqueue rules**
  - `BridgeUrlValidatorTest`: accepts `https://nibs.example.com/` → `"https://nibs.example.com"`; rejects `http://...`, blank, missing host, `https://user:pass@nibs.example.com`.
  - `BridgePreferencesTest`: defaults disabled; encrypts token on save; decrypts on reload; handles `decrypt()` returning `null` safely as empty token without crashing.
  - `TransactionRepositoryTest`: does NOT enqueue when bridge disabled; enqueues exactly 1 row when enabled and newly captured; does NOT enqueue on duplicate notification; manual entry enqueues only when `forwardToBridge = true`.

- [ ] **Step 3: Run tests to confirm RED**
  - Run: `./gradlew :app:testDebugUnitTest --tests "com.hdhr.nibs.data.bridge.*" --tests "com.hdhr.nibs.data.repo.TransactionRepositoryTest"`
  - Expected: FAIL.

- [ ] **Step 4: Implement Room `v2` entities/DAO/migration, `BridgeUrlValidator`, `SecretCipher`, `BridgePreferences`, and repository outbox hooks**
  - In `TransactionRepository.saveCapturedNotification`: insert `PendingForwardEntity` inside the same `runInTransaction` block only when `!isDuplicate && shouldEnqueueForward()`. Invoke `onForwardEnqueued()` after the transaction completes!

- [ ] **Step 5: Run full unit test suite to verify GREEN and inspect exported Room schema JSON**
  - Run: `./gradlew :app:testDebugUnitTest`
  - Expected: PASS and `app/schemas/com.hdhr.nibs.data.db.NibsDatabase/2.json` created.

- [ ] **Step 6: Commit**
  - Commit: `feat(android): add Room v2 outbox migration and Keystore bridge config`.

---

### Task 6: Android Bridge HTTP Client, Outbox Drainer & `WorkManager` Worker (TDD)

**Files:**
- Create: `app/src/main/java/com/hdhr/nibs/data/bridge/BridgeApiClient.kt`
- Create: `app/src/main/java/com/hdhr/nibs/data/bridge/BridgeOutboxDrainer.kt`
- Create: `app/src/main/java/com/hdhr/nibs/data/bridge/BridgeForwardWorker.kt`
- Create: `app/src/main/java/com/hdhr/nibs/data/bridge/BridgeSyncScheduler.kt`
- Modify: `app/src/main/java/com/hdhr/nibs/NibsApplication.kt`, `app/src/main/AndroidManifest.xml`, `app/proguard-rules.pro`
- Test: `app/src/test/java/com/hdhr/nibs/data/bridge/BridgeOutboxDrainerTest.kt`

**Interfaces:**
- Consumes: `TransactionRepository`, `BridgePreferences`, `PendingForwardEntity`.
- Produces:
  - `sealed interface SendResult`: `Success`, `RetryableError(val message: String)`, `PermanentError(val message: String)`
  - `interface BridgeApiClient { suspend fun sendTransaction(config: BridgeConfig, item: PendingForwardEntity): SendResult; suspend fun sendTest(config: BridgeConfig): SendResult }`
  - `BridgeOutboxDrainer(repository, preferences, apiClient)` with `suspend fun drain(): DrainOutcome` (`Done`, `RetryLater`)
  - `BridgeSyncScheduler.enqueue(context)` (`OneTimeWorkRequestBuilder<BridgeForwardWorker>`, `NetworkType.CONNECTED`, `BackoffPolicy.EXPONENTIAL`, `ExistingWorkPolicy.KEEP`)

- [ ] **Step 1: Write failing unit tests in `BridgeOutboxDrainerTest.kt`**
  - Skips network call and returns `Done` when bridge is disabled or unconfigured.
  - Deletes pending row on `Success` and continues draining remaining rows.
  - Increments `attempts`, saves `lastError`, stops drain, and returns `RetryLater` on `RetryableError`.
  - Increments `attempts`, saves `lastError`, keeps row for visibility, and returns `Done` (no infinite loop!) on `PermanentError`.

- [ ] **Step 2: Run tests to confirm RED**
  - Run: `./gradlew :app:testDebugUnitTest --tests "com.hdhr.nibs.data.bridge.BridgeOutboxDrainerTest"`
  - Expected: FAIL.

- [ ] **Step 3: Implement `BridgeApiClient`, `BridgeOutboxDrainer`, `BridgeForwardWorker`, `BridgeSyncScheduler`, wire `NibsApplication` & `AndroidManifest.xml`**
  - `HttpBridgeApiClient`: `HttpsURLConnection` (reject non-HTTPS scheme before connecting!), `10_000` ms connect/read timeout, `Authorization: Bearer <token>`, `org.json.JSONObject` body, never logs token. Maps `200..299` → `Success`, `400`/`401`/`403`/`404`/`413` → `PermanentError`, `408`/`429`/`5xx`/`IOException` → `RetryableError`.
  - `AndroidManifest.xml`: add `<uses-permission android:name="android.permission.INTERNET" />` and `android:usesCleartextTraffic="false"`.
  - `proguard-rules.pro`: keep `BridgeForwardWorker` constructor for WorkManager reflection.

- [ ] **Step 4: Run full unit tests to verify GREEN**
  - Run: `./gradlew :app:testDebugUnitTest`
  - Expected: PASS.

- [ ] **Step 5: Commit**
  - Commit: `feat(android): add HTTPS bridge client, outbox drainer, and WorkManager worker`.

---

### Task 7: Android Settings Bridge UI & Manual Forward Checkbox (TDD for ViewModel)

**Files:**
- Modify: `app/src/main/java/com/hdhr/nibs/ui/MainUiState.kt`, `MainViewModel.kt`, `SettingsSheet.kt`, `AddManualDialog.kt`, `TransactionsScreen.kt`, `MainActivity.kt`
- Test: `app/src/test/java/com/hdhr/nibs/ui/MainViewModelTest.kt`

**Interfaces:**
- Consumes: `BridgePreferences`, `BridgeApiClient`, `BridgeUrlValidator`, `TransactionRepository`, `BridgeSyncScheduler`.
- Produces:
  - `MainUiState` adds `bridgeConfig: BridgeConfig`, `pendingForwards: List<PendingForwardEntity>`.
  - `MainViewModel` adds `saveBridgeConfig(enabled, serverUrl, ingestToken): String?`, `suspend fun testBridgeConnection(): Result<String>`, `retryPendingForwards()`, and updates `addManualTransaction(..., forwardToBridge: Boolean = false)`.

- [ ] **Step 1: Add failing ViewModel tests in `MainViewModelTest.kt`**
  - Rejects `http://` URL when enabling bridge; trims trailing `/` and persists valid HTTPS config + triggers retry when pending rows exist.
  - Allows disabling bridge cleanly even if URL/token fields are blank.
  - `addManualTransaction(..., forwardToBridge = true)` passes flag through to repository.
  - `pendingForwards` flows into `uiState`.

- [ ] **Step 2: Run tests to confirm RED**
  - Run: `./gradlew :app:testDebugUnitTest --tests "com.hdhr.nibs.ui.MainViewModelTest"`
  - Expected: FAIL.

- [ ] **Step 3: Update `MainUiState`, `MainViewModel`, `SettingsSheet`, `AddManualDialog`, `TransactionsScreen`, and `MainActivity`**
  - `SettingsSheet`: compact **Telegram bridge** card inside existing single `LazyColumn` with toggle (off caption `"Off — app makes zero network requests"`), URL input, masked token input with visibility toggle, Save button, Test button (shows result via in-sheet `SnackbarHost`), status line (`All synced` / `N pending` / `N failed: <lastError>` + Retry button).
  - `AddManualDialog`: unchecked `"Send to Telegram"` checkbox rendered only when `bridgeConfig.enabled && bridgeConfig.isConfigured`.

- [ ] **Step 4: Run full unit test suite and assemble debug APK**
  - Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug`
  - Expected: `BUILD SUCCESSFUL`, all tests pass.

- [ ] **Step 5: Commit**
  - Commit: `feat(android): add opt-in Telegram bridge settings UI and manual send checkbox`.

---

### Task 8: CI Checks, README, Whole-Branch Review & Publish `v0.2.0`

**Files:**
- Modify: `.github/workflows/release.yml`, `README.md`
- Create: `.github/workflows/server.yml`

- [ ] **Step 1: Update `.github/workflows/release.yml`, add `.github/workflows/server.yml`, update `README.md`**
  - In `release.yml`: verify merged release manifest has `android:usesCleartextTraffic="false"` (not `"true"`) and validate every `<uses-permission>` name against an explicit allowlist:
    - `android.permission.INTERNET`
    - `android.permission.ACCESS_NETWORK_STATE`
    - `android.permission.WAKE_LOCK`
    - `android.permission.RECEIVE_BOOT_COMPLETED`
    - `android.permission.FOREGROUND_SERVICE`
    - `${applicationId}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`
    (Confirm exact merged permissions from the actual release merged manifest in Step 2!)
  - `.github/workflows/server.yml`: runs `cargo test --locked` and `docker build ./server` when `server/**` changes.
  - `README.md`: update privacy section to explain opt-in forwarding (`INTERNET` present, zero requests while disabled), link `server/README.md`.

- [ ] **Step 2: Run full verification locally**
  - `cargo test --locked --manifest-path server/Cargo.toml`
  - `docker build -t nibs-server:check ./server`
  - `./gradlew :app:testDebugUnitTest`
  - Local R8 release build with throwaway keystore in `/tmp` (deleted immediately afterward) + inspect exact `<uses-permission>` list and `usesCleartextTraffic` in release merged manifest + `apksigner verify`.
  - Validate both workflow YAML files + `bash -n`.

- [ ] **Step 3: Commit, run fresh whole-branch review, fix any Critical/Important issues (TDD)**

- [ ] **Step 4: Merge to `main`, push `main`, tag `v0.2.0`, push tag, and watch `Release APK` publish `nibs-0.2.0.apk`**
  - Confirm `gh release view v0.2.0 -R HDHR/Nibs --json url,assets` shows `nibs-0.2.0.apk` uploaded cleanly.
