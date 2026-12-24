# Nibs — Design Document

**Date:** 2026-12-24  
**Repository:** `HDHR/Nibs`  
**Status:** Draft (pending user approval)

## Intent & Why

The user lends their **Honest** credit card (`com.honestbank.android`) to a friend, who sometimes makes multiple purchases before paying back. Today, totaling those purchases requires reading individual notifications and adding amounts by hand. **Nibs** captures Honest transaction notifications automatically on the device, groups them by date, and lets the user multi-select transactions and copy their combined total in one tap to share with their friend.

## Goals

1. Automatically capture successful Honest card transaction notifications on Android without requiring user login or network access.
2. Store transactions locally and display them grouped by local date (newest first).
3. Support multi-selection across one or more dates (including per-date *Select all*) with a live running total.
4. Copy the selected total to the clipboard in one tap, with a secondary option to copy an itemized breakdown (merchant, amount, and total).
5. Deliver a clean, native Android **Material 3** UI (Jetpack Compose, dynamic color, edge-to-edge).
6. Publish an installable APK on **GitHub Releases** in `HDHR/Nibs` so the user can download and test on their phone.

## Non-Goals (v1)

- Supporting banks/cards other than Honest (`com.honestbank.android`).
- Tracking "settled / paid / reimbursed" state or friend profiles/ledgers (unless added later).
- Cloud sync, accounts, backend APIs, CSV/PDF export, or analytics.
- Reading historical notifications dismissed before Notification Access was granted (disallowed by Android).
- Automated Play Store publishing.

## Anti-Goals

- Capturing, logging, or inspecting notifications from any package other than `com.honestbank.android`.
- Requesting `INTERNET` permission or backing up financial records to Google Drive cloud backup.
- Double-counting Android group summary notifications or duplicate re-posted notifications.
- Dropping or silently failing on Indonesian Rupiah thousands separators (`.` must not be misparsed as decimals).

## Constraints

- **Platform & SDK (Agent call):** `minSdk = 26` (Android 8.0+, native `java.time` without desugaring), `compileSdk = 35`, `targetSdk = 35`.
- **Preinstalled build environment:** OpenJDK 21, Gradle 8.8, Android SDK platforms 34/35/36, build-tools 33.0.2/34.0.0/35.0.0.
- **Observed Honest notification format** (from user screenshot `photo-1.png`):
  - App package: `com.honestbank.android` (`Honest`)
  - Grouped notifications (`FLAG_GROUP_SUMMARY` present on group header; individual children carry the transactions).
  - Example 1 — Title: `✅ ShopeePay`, Body: `Transaksi Rp496.522 sukses.`
  - Example 2 — Title: `✅ DANA`, Body: `Transaksi Rp499.599 sukses.`
  - Amount format: `Rp` followed by optional whitespace and dot-grouped whole Rupiah digits (e.g., `Rp496.522`).
- **Android Notification Listener limits:** Notifications are only captured *after* the user grants Notification Access. OEM battery killers may disconnect the listener unless exempted.
- **Signing & Secrets:** No release keystore or passwords may be committed to Git. Test APKs uploaded to GitHub Releases must be installable on a physical device.

## Approaches Considered

1. **Kotlin + Jetpack Compose + Material 3 + Room (Chosen)**
   - Uses Android's native `NotificationListenerService`, `ClipboardManager`, Material 3 (dynamic color, edge-to-edge, native motion/accessibility), and Room/SQLite directly on ART.
   - R8-shrunk release APK is lightweight (~4–8 MB) with negligible idle RAM/CPU.
   - *Picked by user.*
2. **Kotlin + XML Material Views + raw `SQLiteOpenHelper`**
   - Smaller APK (~1–2 MB), but significantly more UI/state/SQL boilerplate and harder to maintain modern Material 3 interactions.
   - Not picked; Compose's ergonomics outweigh saving a few MB.
3. **Hybrid Kotlin shell + Rust core (`uniffi`/JNI)**
   - Adds NDK/`cargo-ndk`/per-ABI `.so` binaries and JNI glue while still needing Kotlin for `NotificationListenerService` and Material 3 UI. Larger APK and more build complexity with no real performance gain for parsing short text alerts.
   - Not picked.
4. **Mostly Rust UI (Slint/egui/Dioxus/Tauri)**
   - Loses true native Material 3 behavior (Material You theming, native scrolling/sheets, TalkBack), still needs Kotlin glue for notification listening, and typically produces larger APKs.
   - Not picked.

## Decided Design

### Application Identity (Agent call)
- Display name: **Nibs**
- `applicationId` / namespace: `com.hdhr.nibs`
- Initial version: `versionCode = 1`, `versionName = "0.1.0"`

### Architecture
- Single Gradle module (`:app`), clean package separation:
  - `data/db`: Room database (`NibsDatabase`), entities, DAOs.
  - `data/parser`: Pure Kotlin `HonestNotificationParser` (no Android framework dependency except simple input wrapper, easy to unit test).
  - `data/format`: Pure Kotlin `CurrencyFormatter` (IDR dot grouping, e.g. `Rp996.121`) and `ClipboardTextFormatter` (total-only and itemized breakdown strings).
  - `data/repo`: `TransactionRepository` wrapping DAOs and deduplication checks.
  - `service`: `HonestNotificationListenerService` extending `NotificationListenerService`.
  - `ui`: Compose Material 3 screens, theme, ViewModel exposing immutable `StateFlow<MainUiState>`.

### Notification Ingestion & Parsing Rules
- **Package filter (hard gate):** Immediately return if `sbn.packageName != "com.honestbank.android"`.
- **Group summary filter:** Ignore notifications with `Notification.FLAG_GROUP_SUMMARY`.
- **Title/text extraction:** Read `Notification.EXTRA_TITLE` and `Notification.EXTRA_TEXT` (falling back to `EXTRA_BIG_TEXT` if `EXTRA_TEXT` is blank). Trim whitespace.
- **Merchant extraction:** Strip leading checkmark emoji(s) (`✅`, `\u2705`, `\uFE0F`, variation selectors) and leading/trailing whitespace/punctuation. Default to `"Honest Transaction"` only if a valid amount matches and the cleaned title is empty.
- **Amount parsing (strict v1 rule):**
  - Match `Transaksi\s+Rp\s*([\d.]+)\s+sukses\.?` (case-insensitive) against the notification text.
  - Reject ambiguous/non-success messages (e.g., pending, declined, promo, bill reminder) so non-transactions never inflate totals.
  - Strip `.` thousand separators and parse as positive `Long` (reject `<= 0`, overflow, or unexpected comma decimals so malformed strings appear in the raw unmatched log rather than corrupting totals).
- **Timestamp & date grouping:** Use `sbn.postTime` (epoch ms). Group by `LocalDate` in the device's default `ZoneId` (newest date first, transactions within a date newest first).
- **Deduplication (Agent call):**
  - Two layers prevent double-counting:
    1. Exact Android notification re-post: store `sourceKey = sbn.key` and `sourcePostTime = sbn.postTime` (`Long?`); ignore if any row (including soft-deleted tombstones) already matches `(sourceKey, sourcePostTime)`.
    2. Re-emitted duplicate (e.g., notification cleared & re-posted with a new key): ignore if any non-manual row (including tombstones) has the exact same `(merchant.lowercase(), amountIdr)` within a 60-second window (`|postTime - existing.postedAtMillis| <= 60_000`).
  - Intentional identical back-to-back purchases > 60 seconds apart are both kept.
- **Active notifications on connect (Agent call):**
  - In `HonestNotificationListenerService.onListenerConnected()`, scan `activeNotifications` through the exact same package filter, group-summary filter, parser, and deduplication path. This captures Honest alerts already sitting in the shade at first setup or after an OEM listener disconnect, without resurrecting previously deleted items (protected by `isDeleted` tombstones below).
- **Unmatched notification log (Agent call):**
  - If a non-summary notification from `com.honestbank.android` fails to match the transaction regex, save `(title, text, postedAtMillis, reason)` into `unmatched_notifications`, pruned to the **latest 50 rows** inside the same write operation.
  - Lets the user see if Honest ever changes wording (e.g., English text, QRIS wording, or refunds) without needing Logcat or capturing any other app's data.

### Data Model (Room)
- **`transactions`** table:
  - `id: Long` (autoGenerate primary key)
  - `merchant: String`
  - `amountIdr: Long` (exact integer Rupiah, never Double/Float)
  - `postedAtMillis: Long`
  - `localDate: String` (ISO-8601 `yyyy-MM-dd` in device zone at capture time; indexed for grouping — Agent call: storing `localDate` keeps grouping fast and deterministic even across travel/timezone changes)
  - `isManual: Boolean` (default `false`)
  - `isDeleted: Boolean` (default `false`; soft-delete tombstone so deleting a transaction whose notification is still in the shade does not resurrect it on reconnect; UI queries filter `WHERE isDeleted = 0`, while dedup queries check all rows; Undo simply flips `isDeleted = false`)
  - `sourceKey: String?` (nullable for manual entries)
  - `sourcePostTime: Long?` (nullable for manual entries; stores `sbn.postTime` for exact re-post dedup)
  - `rawText: String?` (original notification body, nullable for manual entries)
- **`unmatched_notifications`** table:
  - `id: Long` (autoGenerate primary key)
  - `title: String`
  - `text: String`
  - `postedAtMillis: Long`
  - `reason: String`

### User Interface (Material 3 / Jetpack Compose)
- **Theme:** Material 3 with dynamic color on Android 12+ (`Build.VERSION_CODES.S`), clean purple-tinted fallback palette otherwise, automatic light/dark mode, edge-to-edge system bars.
- **Main screen (`TransactionsScreen`):**
  - Top app bar: `Nibs` title, actions for **Add manual** (`+`) and **Settings** (gear icon).
  - **Permission banner** (shown whenever Notification Access is not enabled for Nibs): card explaining why access is needed with a button opening `Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS`. Re-checked on `ON_RESUME`.
  - **Empty state:** Clear message when there are no captured transactions yet (distinguishing "permission missing" vs. "waiting for Honest notifications").
  - **Date-grouped list (`LazyColumn`):**
    - Sticky/section date header: `Today`, `Yesterday`, or `22 Dec 2026` (using device locale-friendly date format) + a compact date subtotal + **Select all / Clear** toggle chip/text button for that date.
    - Transaction row: Material 3 card/list item with merchant name, time (`HH:mm`), optional small `Manual` badge for manually added entries, formatted amount (`Rp496.522`), and selection checkbox indicator.
    - **Interaction:** Tapping any row toggles selection (works directly without requiring long-press, so multi-selecting is fast). Multi-selection works seamlessly across dates.
    - **Delete:** Swipe-to-dismiss (end-to-start) soft-deletes a row (`isDeleted = true`) with a Snackbar offering **Undo** (restores `isDeleted = false`).
  - **Floating bottom selection bar** (animated slide-up whenever `selectedIds.isNotEmpty()`):
    - Shows count and exact live total: e.g., `2 selected · Rp996.121`.
    - Primary button: **Copy** — copies `Rp996.121` to clipboard and shows a confirmation snackbar/toast (`Copied Rp996.121`). Configurable in Settings between `Rp996.121` (default) and plain digits `996121`.
    - Secondary icon/text button: **Copy list** (breakdown) — copies:
      ```text
      ShopeePay - Rp496.522
      DANA - Rp499.599
      Total: Rp996.121
      ```
    - **Clear** icon button (`X`) clears current selection.
    - Selection persists across configuration changes (rotation) via ViewModel state, pruning IDs if rows are deleted.
- **Add Manual Transaction sheet/dialog:**
  - Merchant name (required, non-blank), Amount in IDR (digits only, parsed as positive `Long`), Date (defaults to today) & Time (defaults to now). Inserts with `isManual = true`.
- **Settings / Debug sheet or screen:**
  - Notification Access status + button to open system Notification Access settings.
  - Battery optimization guidance + shortcut to open `Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` (no privileged `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` permission needed; just links to the general settings screen so Play/install warnings stay clean).
  - Copy format preference (`Rp996.121` default vs `996121` digits only), stored in `SharedPreferences` (Agent call: lightweight `SharedPreferences` avoids pulling an extra DataStore dependency).
  - **Unmatched Honest Notifications** list (reads up to 50 rows from `unmatched_notifications`) with a *Copy* button per row and *Clear log* action, so the user can share raw text if Honest changes notification formats.

### Security & Privacy
- **No `INTERNET` permission** declared in `AndroidManifest.xml`.
- **`android:allowBackup="false"`** and `dataExtractionRules` excluding local DB/prefs.
- **`HonestNotificationListenerService`** protected with `android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"` and `android:exported="true"` (required by Android).
- **Strict package allowlist:** `com.honestbank.android` is hardcoded as the sole source inspected; all other `StatusBarNotification` events return immediately before reading extras.
- **No secrets in repo:** Keystore files and passwords are excluded via `.gitignore`.

### Build, Testing & GitHub Release Pipeline
- **Gradle setup:** Include Gradle Wrapper (`gradlew`, `gradlew.bat`, `gradle/wrapper/*`) targeting Gradle 8.8 + `gradle/libs.versions.toml` version catalog.
- **Verification / Tests:**
  - JVM unit tests (`./gradlew testDebugUnitTest`):
    - `HonestNotificationParserTest` (screenshot samples, emoji/variation selectors, whitespace variants, non-success messages, malformed amounts, large IDR amounts, overflow, empty title).
    - `CurrencyFormatterTest` and `ClipboardTextFormatterTest` (exact dot separators, `Rp` vs digits-only, single vs multi-item breakdown, ordering).
    - Deduplication & tombstone logic tests (exact `(sourceKey, sourcePostTime)`, 60-second `(merchant, amount)` window, >60s allowed, soft-deleted rows block resurrection on reconnect and Undo restores visibility).
    - `MainViewModelTest` (date grouping, multi-select across dates, per-date select-all/clear, soft-delete + undo, copy selection behavior).
  - Build verification: `./gradlew assembleRelease` (with R8 minification & resource shrinking enabled) succeeds cleanly.
- **APK Signing for GitHub Release (decided by user: persistent keystore):**
  - User generates a persistent release keystore locally (never committed to git, never pasted into chat) and stores 4 repository secrets in GitHub (`Settings → Secrets and variables → Actions`):
    - `KEYSTORE_BASE64` — base64-encoded `.jks` keystore (single line, no newlines)
    - `KEYSTORE_PASSWORD` — keystore password
    - `KEY_ALIAS` — key alias (e.g., `nibs`)
    - `KEY_PASSWORD` — key password (same as keystore password for PKCS12)
  - In `app/build.gradle.kts`, configure `signingConfigs.release` from environment variables / Gradle properties (`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`).
  - Fail fast on `assembleRelease` in CI if any of the 4 signing secrets are missing, so a release APK can never silently fall back to an ephemeral debug key and wipe installed user data on update. Keep `assembleDebug` usable locally without signing secrets.
  - Document the keystore generation and GitHub Secrets setup steps in `README.md`.
- **Single-Owner Release Strategy (Agent call):**
  - **`.github/workflows/release.yml`** is the sole publisher of `v*` GitHub Releases (including `v0.1.0`), because only GitHub Actions has access to the user's persistent signing secrets.
  - Workflow triggers on `push.tags: ['v*']` and `workflow_dispatch` (with a guard so it never silently overwrites an already-published asset of the same name).
  - Workflow steps: verify signing secrets exist → decode `KEYSTORE_BASE64` to a temp file outside the repo (deleted in `always()` cleanup) → run `./gradlew testDebugUnitTest assembleRelease` → rename APK to `nibs-<tag-or-version>.apk` → publish to GitHub Releases via `softprops/action-gh-release` (`permissions: contents: write`).
  - Local VM verification runs `./gradlew testDebugUnitTest assembleDebug` and an unsigned R8 compile check (or temporary throwaway local check keystore outside the repo, never published) before pushing.

## Left to the Builder

- Exact AGP, Kotlin, Compose BOM, Room, KSP, and AndroidX dependency versions compatible with Gradle 8.8, OpenJDK 21, and `compileSdk = 35`.
- Exact Material 3 fallback color palette hex values, typography spacing, and adaptive launcher icon vector drawable for Nibs.
- Exact `SwipeToDismissBox` / `Card` animation timings and Snackbar copy wording.
- Choosing between `SharedPreferences` directly vs a tiny wrapper interface for the copy format preference.
- Minor helper decomposition within the decided package layout.
