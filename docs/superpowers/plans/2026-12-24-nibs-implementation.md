# Nibs Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build **Nibs**, an offline-only native Android Material 3 app that captures Honest card (`com.honestbank.android`) transaction notifications, groups them by local date, lets users multi-select and copy the total (or itemized breakdown), and publishes signed APKs via GitHub Actions Releases using the user's persistent keystore.

**Architecture:** Single-module Android project (`:app`) using Kotlin, Jetpack Compose Material 3, Room (SQLite via KSP), and a hardened `NotificationListenerService`. Pure Kotlin parser, formatter, and ingest handler classes keep business logic decoupled from Android framework APIs for fast JVM unit tests; `MainViewModel` exposes immutable `StateFlow<MainUiState>`. GitHub Actions (`.github/workflows/release.yml`) is the sole publisher of signed `v*` release APKs using the user's repository secrets.

**Tech Stack:** Kotlin `2.0.21`, AGP `8.6.1`, Gradle `8.8`, OpenJDK `21`, KSP `2.0.21-1.0.27` (`ksp.useKSP2=false` for Room `2.6.1`), Compose BOM `2024.10.01`, Material 3, Room `2.6.1`, Coroutines `1.9.0`, Lifecycle `2.8.7`, Activity Compose `1.9.3`, Core KTX `1.15.0`, JUnit `4.13.2`, GitHub Actions.

**Spec:** [docs/superpowers/specs/2026-12-24-nibs-design.md](../specs/2026-12-24-nibs-design.md)

## Global Constraints

- Display name: `Nibs`; `applicationId` and `namespace`: `com.hdhr.nibs`; `versionCode = 1`; `versionName = "0.1.0"`.
- SDK levels: `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`.
- Hardcoded sole notification package: `com.honestbank.android` — return immediately for any other package before reading extras.
- No `android.permission.INTERNET` anywhere in the merged manifest.
- `android:allowBackup="false"` with explicit `dataExtractionRules` and `fullBackupContent` excluding database and preferences.
- `HonestNotificationListenerService` must declare `android:exported="true"` and `android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"`.
- Amounts are exact integer Rupiah stored as `Long` (never `Double` or `Float`).
- Unmatched notification log holds strictly `com.honestbank.android` non-summary notifications, capped at latest 50 rows.
- `release` build type enables `isMinifyEnabled = true` and `isShrinkResources = true`.
- Never commit keystores or signing passwords; CI fails fast if any of `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` is missing (no silent fallback to debug signing for releases).
- `.github/workflows/release.yml` is the sole publisher of `v*` GitHub Releases and never overwrites an existing release asset of the same name.

## Review Focus

1. **Non-breaking spaces & `EXTRA_BIG_TEXT` fallback:** Honest/OEM notifications sometimes emit `\u00A0` after `Rp` or leave `EXTRA_TEXT` blank while putting the sentence in `EXTRA_BIG_TEXT` — parser normalizes Unicode spaces and ingest handler falls back to `EXTRA_BIG_TEXT`. (Pinned in Tasks 2 and 4.)
2. **Emoji variation selectors & empty merchant title:** Titles like `✅\uFE0F ShopeePay` or `✅   ` must strip cleanly without leaving stray invisible characters, and empty cleaned titles fall back to `"Honest Transaction"`. (Pinned in Task 2.)
3. **Tombstone & dedup boundaries:** Deleting a transaction while its notification sits in the shade must prevent `onListenerConnected()` from resurrecting it; dedup window is inclusive at `60_000L` ms and allows duplicates at `60_001L` ms; manual rows never suppress incoming notifications. (Pinned in Task 3.)
4. **Cross-date selection & delete pruning:** Toggling *Select all / Clear* on one date must not disturb selections on other dates, and soft-deleting a selected row must immediately remove it from `selectedIds` and decrement the live total (with Undo restoring the row cleanly). (Pinned in Task 5.)
5. **Release signing fail-fast & R8 keep rules:** Missing signing secrets must fail `assembleRelease` immediately when `REQUIRE_RELEASE_SIGNING=true`, and R8 shrinking must keep Room generated code and `HonestNotificationListenerService` usable. (Pinned in Tasks 1 and 6.)

---

## File Structure

- Root build & config: `.gitignore`, `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, `gradlew`, `gradlew.bat`, `gradle/wrapper/*`
- App module config & resources:
  - `app/build.gradle.kts`, `app/proguard-rules.pro`
  - `app/src/main/AndroidManifest.xml`
  - `app/src/main/res/values/strings.xml`, `app/src/main/res/values/themes.xml`
  - `app/src/main/res/xml/backup_rules.xml`, `app/src/main/res/xml/data_extraction_rules.xml`
  - `app/src/main/res/drawable/ic_launcher_foreground.xml`, `ic_launcher_background.xml`, `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`, `ic_launcher_round.xml`
- Data layer (`app/src/main/java/com/hdhr/nibs/data/`):
  - `parser/HonestNotificationParser.kt` — pure Kotlin title/body parser returning sealed `ParseResult`
  - `format/CurrencyFormatter.kt` — exact IDR formatting (`Rp996.121` and `996121`)
  - `format/ClipboardTextFormatter.kt` — total-only and itemized breakdown clipboard text
  - `db/TransactionEntity.kt`, `db/UnmatchedNotificationEntity.kt` — Room entities
  - `db/TransactionDao.kt`, `db/UnmatchedNotificationDao.kt`, `db/NibsDatabase.kt` — Room DAOs and database
  - `prefs/CopyPreferences.kt` — `CopyFormat` enum, `CopyPreferences` interface, `SharedPrefsCopyPreferences`
  - `repo/TransactionRepository.kt` — dedup, soft-delete/undo, manual insert, 50-row unmatched log pruning
- Service layer (`app/src/main/java/com/hdhr/nibs/service/`):
  - `NotificationIngestHandler.kt` — pure Kotlin allowlist/summary/fallback/delegation handler
  - `HonestNotificationListenerService.kt` — Android `NotificationListenerService` wrapper
  - `NotificationAccessHelper.kt` — listener permission check + settings intent helpers
- App entry (`app/src/main/java/com/hdhr/nibs/`):
  - `NibsApplication.kt` — manual lightweight DI holder (`database`, `repository`, `copyPreferences`)
  - `MainActivity.kt` — edge-to-edge host activity setting up theme & `TransactionsScreen`
- UI layer (`app/src/main/java/com/hdhr/nibs/ui/`):
  - `theme/Theme.kt` — Material 3 dynamic color + purple-tinted fallback palette
  - `DateLabelFormatter.kt` — `Today`, `Yesterday`, `22 Dec 2026` labels & `HH:mm`
  - `MainUiState.kt` — immutable UI state, date section model, copy actions
  - `MainViewModel.kt` — combines flows, manages selection, manual add, delete/undo, copy format, unmatched log
  - `TransactionsScreen.kt` — scaffold, top bar, permission banner, date-grouped list, swipe-to-dismiss, floating selection bar
  - `AddManualDialog.kt` — manual transaction input dialog with date/time defaults and validation
  - `SettingsSheet.kt` — permission status, battery optimization shortcut, copy format selector, unmatched Honest log viewer
- Tests (`app/src/test/java/com/hdhr/nibs/`):
  - `data/parser/HonestNotificationParserTest.kt`
  - `data/format/CurrencyFormatterTest.kt`
  - `data/format/ClipboardTextFormatterTest.kt`
  - `data/repo/TransactionRepositoryTest.kt`
  - `service/NotificationIngestHandlerTest.kt`
  - `ui/MainViewModelTest.kt`
- CI & Docs:
  - `.github/workflows/release.yml`
  - `README.md`

---

### Task 1: Project Scaffolding, Gradle Wrapper & Android Manifest

**Files:**
- Create: `.gitignore`, `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`
- Create: `gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar`, `gradle/wrapper/gradle-wrapper.properties` (generated via `gradle wrapper --gradle-version 8.8`)
- Create: `app/build.gradle.kts`, `app/proguard-rules.pro`
- Create: `app/src/main/AndroidManifest.xml`
- Create: `app/src/main/res/values/strings.xml`, `app/src/main/res/values/themes.xml`
- Create: `app/src/main/res/xml/backup_rules.xml`, `app/src/main/res/xml/data_extraction_rules.xml`
- Create: `app/src/main/res/drawable/ic_launcher_background.xml`, `app/src/main/res/drawable/ic_launcher_foreground.xml`, `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`, `app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml`
- Create: `app/src/main/java/com/hdhr/nibs/NibsApplication.kt`

**Interfaces:**
- Produces: Gradle project `:app` with `com.hdhr.nibs`, Room + KSP (`ksp.useKSP2=false`), Compose Material 3, Coroutines (`kotlinx-coroutines-test` in `testImplementation`), JUnit 4, and `REQUIRE_RELEASE_SIGNING` fail-fast check in `app/build.gradle.kts`.

- [ ] **Step 1: Write root Gradle files, version catalog, and `.gitignore`**
  - `.gitignore` excludes `*.jks`, `*.keystore`, `keystore.properties`, `local.properties`, `.gradle/`, `**/build/`, `.idea/`, `*.iml`, `*.apk`, `*.aab`.
  - `gradle/libs.versions.toml` pins: `agp = "8.6.1"`, `kotlin = "2.0.21"`, `ksp = "2.0.21-1.0.27"`, `composeBom = "2024.10.01"`, `room = "2.6.1"`, `coreKtx = "1.15.0"`, `activityCompose = "1.9.3"`, `lifecycle = "2.8.7"`, `coroutines = "1.9.0"`, `junit = "4.13.2"`. Plugins: `android-application`, `kotlin-android`, `kotlin-compose`, `ksp`.
  - `gradle.properties` sets `org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8`, `android.useAndroidX=true`, `kotlin.code.style=official`, `android.nonTransitiveRClass=true`, `ksp.useKSP2=false`.

- [ ] **Step 2: Generate Gradle wrapper targeting `8.8`**
  - Run: `gradle wrapper --gradle-version 8.8` in `/home/antigravity/HDHR/Nibs`.
  - Expected: `gradlew`, `gradlew.bat`, and `gradle/wrapper/*` created with exit code 0.

- [ ] **Step 3: Write `app/build.gradle.kts`, `app/proguard-rules.pro`, manifest, resources, backup XML, adaptive launcher icon, and minimal `NibsApplication.kt`**
  - `app/build.gradle.kts`:
    - `namespace = "com.hdhr.nibs"`, `applicationId = "com.hdhr.nibs"`, `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`, `versionCode = 1`, `versionName = "0.1.0"`.
    - `compileOptions` / `kotlinOptions` target Java 17 bytecode (runs cleanly on JDK 21 and Android runtime).
    - `buildFeatures { compose = true }`.
    - `signingConfigs.create("release")` reads `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` from Gradle properties or `System.getenv(...)`.
    - Check signing variables only when a release packaging task (e.g. `assembleRelease` / `bundleRelease`) is requested (so debug builds and unit tests always work without secrets): if any of the 4 is blank and `REQUIRE_RELEASE_SIGNING == "true"` (or `REQUIRE_RELEASE_SIGNING != "false"`), throw `GradleException` naming the missing variables (never fall back to debug signing). For local unsigned/check builds with `REQUIRE_RELEASE_SIGNING=false`, leave `signingConfig = null`.
    - `buildTypes.release`: `isMinifyEnabled = true`, `isShrinkResources = true`, `proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")`.
    - Dependencies: Core KTX, Activity Compose, Lifecycle runtime/viewmodel Compose, Compose BOM + `ui`, `ui-tooling-preview`, `material3`, `material-icons-extended`, Room `room-runtime` + `room-ktx` + `ksp(room-compiler)`, `kotlinx-coroutines-android`, `junit`, `kotlinx-coroutines-test`.
  - `app/proguard-rules.pro`: keep rules for Room generated impl classes, `HonestNotificationListenerService`, and line numbers for readable crash traces.
  - `AndroidManifest.xml`: zero `INTERNET` permission, `android:name=".NibsApplication"`, `android:allowBackup="false"`, `android:dataExtractionRules="@xml/data_extraction_rules"`, `android:fullBackupContent="@xml/backup_rules"`, `android:theme="@style/Theme.Nibs"`. (Register `MainActivity` and `HonestNotificationListenerService` in Tasks 4/5 or minimal stub? Register them only when their classes exist so the manifest never references missing classes!)
  - `backup_rules.xml` & `data_extraction_rules.xml`: exclude `database` and `sharedpref` domains (`domain="database" path="."`, `domain="sharedpref" path="."`).
  - Simple purple-tinted Material adaptive vector icon (`ic_launcher_background.xml`, `ic_launcher_foreground.xml`, `mipmap-anydpi-v26/ic_launcher*.xml`) representing a receipt/card notch (`N`).

- [ ] **Step 4: Verify compilation and fail-fast signing guard**
  - Run: `./gradlew :app:compileDebugKotlin`
  - Expected: `BUILD SUCCESSFUL`.
  - Run: `REQUIRE_RELEASE_SIGNING=true ./gradlew :app:assembleRelease`
  - Expected: non-zero exit mentioning missing `KEYSTORE_FILE` / signing secrets.

- [ ] **Step 5: Commit**
  - Stage Task 1 files and commit: `chore: scaffold Android project with Material 3, Room, and signing config`.

---

### Task 2: Pure Kotlin Parser & Formatters (TDD)

**Files:**
- Create: `app/src/main/java/com/hdhr/nibs/data/parser/HonestNotificationParser.kt`
- Create: `app/src/main/java/com/hdhr/nibs/data/format/CurrencyFormatter.kt`
- Create: `app/src/main/java/com/hdhr/nibs/data/format/ClipboardTextFormatter.kt`
- Test: `app/src/test/java/com/hdhr/nibs/data/parser/HonestNotificationParserTest.kt`
- Test: `app/src/test/java/com/hdhr/nibs/data/format/CurrencyFormatterTest.kt`
- Test: `app/src/test/java/com/hdhr/nibs/data/format/ClipboardTextFormatterTest.kt`

**Interfaces:**
- Produces:
  - `sealed interface ParseResult`:
    - `data class Matched(val merchant: String, val amountIdr: Long) : ParseResult`
    - `data class Unmatched(val reason: String) : ParseResult`
  - `object HonestNotificationParser { fun parse(title: String, text: String): ParseResult }`
  - `enum class CopyFormat { WITH_RP, DIGITS_ONLY }`
  - `object CurrencyFormatter { fun formatIdr(amountIdr: Long): String; fun formatForCopy(amountIdr: Long, format: CopyFormat): String }`
  - `data class CopyLineItem(val merchant: String, val amountIdr: Long)`
  - `object ClipboardTextFormatter { fun formatTotal(totalIdr: Long, format: CopyFormat): String; fun formatBreakdown(items: List<CopyLineItem>): String }`

- [ ] **Step 1: Write failing unit tests for parser and formatters**
  - `HonestNotificationParserTest`:
    - `parse("✅ ShopeePay", "Transaksi Rp496.522 sukses.")` → `Matched("ShopeePay", 496_522L)`
    - `parse("✅ DANA", "Transaksi Rp499.599 sukses.")` → `Matched("DANA", 499_599L)`
    - `parse("✅\uFE0F  Tokopedia ", "TRANSAKSI RP\u00A01.250.000 SUKSES")` → `Matched("Tokopedia", 1_250_000L)`
    - `parse("✅", "Transaksi Rp50.000 sukses.")` → `Matched("Honest Transaction", 50_000L)`
    - `parse("  ", "Transaksi Rp50.000 sukses.")` → `Matched("Honest Transaction", 50_000L)`
    - `parse("Honest", "Pembayaran gagal untuk Rp50.000")` → `Unmatched`
    - `parse("Promo", "Cashback Rp25.000 menanti!")` → `Unmatched`
    - `parse("ShopeePay", "Transaksi Rp10.000,50 sukses.")` → `Unmatched`
    - `parse("ShopeePay", "Transaksi Rp0 sukses.")` → `Unmatched`
    - `parse("ShopeePay", "Transaksi Rp.. sukses.")` → `Unmatched`
    - `parse("ShopeePay", "Transaksi Rp99.999.999.999.999.999.999 sukses.")` → `Unmatched`
    - `parse("ShopeePay", "Transaksi Rp9.999.999.999.999 sukses.")` → `Matched("ShopeePay", 9_999_999_999_999L)`
  - `CurrencyFormatterTest`:
    - `formatIdr(496_522L)` → `"Rp496.522"`, `formatIdr(996_121L)` → `"Rp996.121"`, `formatIdr(0L)` → `"Rp0"`, `formatIdr(1_250_000_000L)` → `"Rp1.250.000.000"`
    - `formatForCopy(996_121L, CopyFormat.WITH_RP)` → `"Rp996.121"`, `formatForCopy(996_121L, CopyFormat.DIGITS_ONLY)` → `"996121"`
  - `ClipboardTextFormatterTest`:
    - `formatTotal(996_121L, CopyFormat.WITH_RP)` → `"Rp996.121"`, `formatTotal(996_121L, CopyFormat.DIGITS_ONLY)` → `"996121"`
    - `formatBreakdown(listOf(CopyLineItem("ShopeePay", 496_522L), CopyLineItem("DANA", 499_599L)))` → `"ShopeePay - Rp496.522\nDANA - Rp499.599\nTotal: Rp996.121"`
    - `formatBreakdown(listOf(CopyLineItem("ShopeePay", 496_522L)))` → `"ShopeePay - Rp496.522\nTotal: Rp496.522"`

- [ ] **Step 2: Run tests to verify failure**
  - Run: `./gradlew :app:testDebugUnitTest --tests "com.hdhr.nibs.data.parser.*" --tests "com.hdhr.nibs.data.format.*"`
  - Expected: FAIL (unresolved symbols).

- [ ] **Step 3: Implement parser, currency formatter, and clipboard formatter**
  - In `HonestNotificationParser`: normalize whitespace (`\u00A0`, tabs, newlines → single space), require whole IDR pattern `(?i)Transaksi\s+Rp\s*(\d{1,3}(?:\.\d{3})*|\d+)\s+sukses\.?` (note: rejects `Rp..`, `Rp10.000,50`, and trailing decimals cleanly because the match fails or check full amount token boundary so `Rp10.000,50` is rejected rather than partially matched!), parse digits-only to `Long` via `toLongOrNull()`, reject `<= 0`. Strip leading `✅` / `\u2705` / `\uFE0F` / `\u200D` / whitespace / leading bullets/punctuation for `merchant`; default blank to `"Honest Transaction"`.
  - In `CurrencyFormatter`: manual deterministic dot-grouping on `Long` (independent of device locale so `en_US` phones never turn `Rp496.522` into `Rp496,522`!).
  - In `ClipboardTextFormatter`: delegate to `CurrencyFormatter`.

- [ ] **Step 4: Run tests to verify pass**
  - Run: `./gradlew :app:testDebugUnitTest --tests "com.hdhr.nibs.data.parser.*" --tests "com.hdhr.nibs.data.format.*"`
  - Expected: PASS (all tests green).

- [ ] **Step 5: Commit**
  - Commit: `feat: add Honest notification parser and IDR clipboard formatters`.

---

### Task 3: Room Database, Tombstone Soft-Delete, Deduplication & Preferences (TDD)

**Files:**
- Create: `app/src/main/java/com/hdhr/nibs/data/db/TransactionEntity.kt`
- Create: `app/src/main/java/com/hdhr/nibs/data/db/UnmatchedNotificationEntity.kt`
- Create: `app/src/main/java/com/hdhr/nibs/data/db/TransactionDao.kt`
- Create: `app/src/main/java/com/hdhr/nibs/data/db/UnmatchedNotificationDao.kt`
- Create: `app/src/main/java/com/hdhr/nibs/data/db/NibsDatabase.kt`
- Create: `app/src/main/java/com/hdhr/nibs/data/prefs/CopyPreferences.kt`
- Create: `app/src/main/java/com/hdhr/nibs/data/repo/TransactionRepository.kt`
- Test: `app/src/test/java/com/hdhr/nibs/data/repo/TransactionRepositoryTest.kt`

**Interfaces:**
- Produces:
  - `TransactionEntity(id: Long = 0, merchant: String, amountIdr: Long, postedAtMillis: Long, localDate: String, isManual: Boolean = false, isDeleted: Boolean = false, sourceKey: String? = null, sourcePostTime: Long? = null, rawText: String? = null)` (indexed on `localDate`, `(sourceKey, sourcePostTime)`)
  - `UnmatchedNotificationEntity(id: Long = 0, title: String, text: String, postedAtMillis: Long, reason: String)`
  - `interface TransactionDao` with `observeActiveTransactions(): Flow<List<TransactionEntity>>`, `insert(entity: TransactionEntity): Long`, `existsBySource(sourceKey: String, sourcePostTime: Long): Boolean`, `existsNonManualDuplicateInWindow(merchantLower: String, amountIdr: Long, minTime: Long, maxTime: Long): Boolean`, `setDeleted(id: Long, deleted: Boolean)`
  - `interface UnmatchedNotificationDao` with `observeLatest(): Flow<List<UnmatchedNotificationEntity>>`, `insert(entity: UnmatchedNotificationEntity): Long`, `pruneToLatest(limit: Int = 50)`, `clearAll()`
  - `NibsDatabase : RoomDatabase` (`version = 1`, `exportSchema = false`)
  - `interface CopyPreferences { val copyFormat: StateFlow<CopyFormat>; fun setCopyFormat(format: CopyFormat) }` + `SharedPrefsCopyPreferences(context: Context)`
  - `interface TransactionRepository` (and `DefaultTransactionRepository`):
    - `fun observeTransactions(): Flow<List<TransactionEntity>>`
    - `fun observeUnmatched(): Flow<List<UnmatchedNotificationEntity>>`
    - `suspend fun saveCapturedNotification(merchant: String, amountIdr: Long, postTimeMillis: Long, sourceKey: String, rawText: String, zoneId: ZoneId = ZoneId.systemDefault()): Boolean` (returns `true` if inserted, `false` if deduplicated)
    - `suspend fun addManualTransaction(merchant: String, amountIdr: Long, postedAtMillis: Long, localDate: LocalDate): Long`
    - `suspend fun logUnmatchedNotification(title: String, text: String, postTimeMillis: Long, reason: String)`
    - `suspend fun softDelete(id: Long)`
    - `suspend fun undoDelete(id: Long)`
    - `suspend fun clearUnmatchedLog()`

- [ ] **Step 1: Write failing unit tests in `TransactionRepositoryTest.kt`**
  - Uses in-memory fake implementations of `TransactionDao` and `UnmatchedNotificationDao`:
    - Saves first captured notification and computes `localDate` (`yyyy-MM-dd`) in given `ZoneId` (e.g., `Asia/Jakarta`).
    - Ignores exact `(sourceKey, sourcePostTime)` re-post (returns `false`).
    - Ignores re-emitted notification with different `sourceKey` and same `merchant.lowercase()` + `amountIdr` within `60_000L` ms (boundary test: `60_000L` ms apart → duplicate ignored; `60_001L` ms apart → saved!).
    - Soft-deleted row (`isDeleted = true`) disappears from `observeTransactions()` yet still blocks re-ingestion via both `(sourceKey, sourcePostTime)` and 60-second window.
    - `undoDelete(id)` restores visibility in `observeTransactions()`.
    - Manual transaction with same merchant & amount within 60 seconds does NOT suppress an incoming Honest notification.
    - `logUnmatchedNotification` inserts row and prunes table so at most 50 newest rows remain (test inserting 55 rows → 50 rows kept, oldest 5 dropped).
    - `clearUnmatchedLog()` empties unmatched rows.

- [ ] **Step 2: Run test to verify failure**
  - Run: `./gradlew :app:testDebugUnitTest --tests "com.hdhr.nibs.data.repo.TransactionRepositoryTest"`
  - Expected: FAIL (unresolved symbols).

- [ ] **Step 3: Implement Room entities, DAOs, database, `CopyPreferences`, and `DefaultTransactionRepository`**
  - Note SQLite query for `existsNonManualDuplicateInWindow`: `SELECT EXISTS(SELECT 1 FROM transactions WHERE isManual = 0 AND LOWER(merchant) = :merchantLower AND amountIdr = :amountIdr AND postedAtMillis BETWEEN :minTime AND :maxTime)`.
  - Note SQLite query for `pruneToLatest(limit)`: `DELETE FROM unmatched_notifications WHERE id NOT IN (SELECT id FROM unmatched_notifications ORDER BY postedAtMillis DESC, id DESC LIMIT :limit)`.
  - Add a Room `insertAndPrune` helper (or run inside `database.withTransaction` when provided; allow an optional transaction runner lambda `runInTransaction: suspend (suspend () -> Unit) -> Unit = { it() }` on `DefaultTransactionRepository` so tests run cleanly without Android!).
  - Make `observeActiveTransactions()` filter `WHERE isDeleted = 0 ORDER BY localDate DESC, postedAtMillis DESC, id DESC`.

- [ ] **Step 4: Run tests and verify Room KSP codegen compiles**
  - Run: `./gradlew :app:testDebugUnitTest --tests "com.hdhr.nibs.data.repo.TransactionRepositoryTest"`
  - Expected: PASS (and KSP generates `NibsDatabase_Impl` + DAOs with zero SQL errors).

- [ ] **Step 5: Commit**
  - Commit: `feat: add Room database, tombstone deduplication repository, and copy preferences`.

---

### Task 4: `HonestNotificationListenerService` & Ingestion Handler (TDD)

**Files:**
- Create: `app/src/main/java/com/hdhr/nibs/service/NotificationIngestHandler.kt`
- Create: `app/src/main/java/com/hdhr/nibs/service/HonestNotificationListenerService.kt`
- Create: `app/src/main/java/com/hdhr/nibs/service/NotificationAccessHelper.kt`
- Modify: `app/src/main/AndroidManifest.xml` (declare `HonestNotificationListenerService`)
- Modify: `app/src/main/java/com/hdhr/nibs/NibsApplication.kt` (wire `database`, `repository`, `copyPreferences`, `ingestHandler`)
- Test: `app/src/test/java/com/hdhr/nibs/service/NotificationIngestHandlerTest.kt`

**Interfaces:**
- Consumes: `HonestNotificationParser`, `ParseResult`, `TransactionRepository`.
- Produces:
  - `data class RawNotificationSnapshot(val packageName: String, val key: String, val postTimeMillis: Long, val isGroupSummary: Boolean, val title: String?, val text: String?, val bigText: String?)`
  - `class NotificationIngestHandler(private val repository: TransactionRepository)`:
    - `companion object { const val HONEST_PACKAGE = "com.honestbank.android" }`
    - `suspend fun handle(snapshot: RawNotificationSnapshot)`
    - `suspend fun handleBatch(snapshots: List<RawNotificationSnapshot>)`
  - `object NotificationAccessHelper { fun isEnabled(context: Context): Boolean; fun openNotificationListenerSettings(context: Context); fun openBatteryOptimizationSettings(context: Context) }`

- [ ] **Step 1: Write failing unit tests in `NotificationIngestHandlerTest.kt`**
  - Non-Honest package (`"com.whatsapp"`, `"com.bca"`) is ignored immediately — neither `saveCapturedNotification` nor `logUnmatchedNotification` is called.
  - Honest notification with `isGroupSummary = true` is ignored immediately.
  - Valid Honest notification (`✅ ShopeePay`, `Transaksi Rp496.522 sukses.`) calls `saveCapturedNotification` with exact merchant, amount, `key`, `postTimeMillis`, and raw text.
  - When `text` is blank/null and `bigText` contains `"Transaksi Rp120.000 sukses."`, handler uses `bigText`.
  - Unmatched Honest non-summary notification logs to `logUnmatchedNotification` with the parser's `reason` (e.g., promo alert, blank title & body).
  - `handleBatch` processes multiple notifications without throwing if one entry is unmatched.

- [ ] **Step 2: Run test to verify failure**
  - Run: `./gradlew :app:testDebugUnitTest --tests "com.hdhr.nibs.service.NotificationIngestHandlerTest"`
  - Expected: FAIL (unresolved symbols).

- [ ] **Step 3: Implement `NotificationIngestHandler`, `HonestNotificationListenerService`, `NotificationAccessHelper`, wire `NibsApplication` and `AndroidManifest.xml`**
  - In `HonestNotificationListenerService`:
    - Return immediately in `onNotificationPosted(sbn)` if `sbn == null || sbn.packageName != NotificationIngestHandler.HONEST_PACKAGE` **before** reading `sbn.notification.extras`.
    - Helper `toSnapshot(sbn: StatusBarNotification): RawNotificationSnapshot` checks `(flags and Notification.FLAG_GROUP_SUMMARY) != 0` and extracts `EXTRA_TITLE`, `EXTRA_TEXT`, `EXTRA_BIG_TEXT` via `getCharSequence(...)?.toString()`.
    - In `onListenerConnected()`, safely read `activeNotifications` inside `runCatching`, filter strictly by `HONEST_PACKAGE` before calling `toSnapshot`, and dispatch `ingestHandler.handleBatch(...)` on `serviceScope`.
    - Cancel `serviceScope` in `onDestroy()`.
  - Register `<service android:name=".service.HonestNotificationListenerService" android:exported="true" android:label="@string/app_name" android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE">` with `android.service.notification.NotificationListenerService` intent-filter.
  - `NotificationAccessHelper.isEnabled(context)` uses `NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)`.

- [ ] **Step 4: Run tests to verify pass**
  - Run: `./gradlew :app:testDebugUnitTest --tests "com.hdhr.nibs.service.NotificationIngestHandlerTest"`
  - Expected: PASS.

- [ ] **Step 5: Commit**
  - Commit: `feat: add Honest notification listener service and ingestion handler`.

---

### Task 5: Material 3 Compose UI, ViewModel & Copy Flow (TDD for ViewModel)

**Files:**
- Create: `app/src/main/java/com/hdhr/nibs/ui/DateLabelFormatter.kt`
- Create: `app/src/main/java/com/hdhr/nibs/ui/MainUiState.kt`
- Create: `app/src/main/java/com/hdhr/nibs/ui/MainViewModel.kt`
- Create: `app/src/main/java/com/hdhr/nibs/ui/theme/Theme.kt`
- Create: `app/src/main/java/com/hdhr/nibs/ui/TransactionsScreen.kt`
- Create: `app/src/main/java/com/hdhr/nibs/ui/AddManualDialog.kt`
- Create: `app/src/main/java/com/hdhr/nibs/ui/SettingsSheet.kt`
- Create: `app/src/main/java/com/hdhr/nibs/MainActivity.kt`
- Modify: `app/src/main/AndroidManifest.xml` (register `MainActivity` launcher)
- Test: `app/src/test/java/com/hdhr/nibs/ui/MainViewModelTest.kt`

**Interfaces:**
- Consumes: `TransactionRepository`, `CopyPreferences`, `CopyFormat`, `CurrencyFormatter`, `ClipboardTextFormatter`, `NotificationAccessHelper`.
- Produces:
  - `DateLabelFormatter.formatHeader(localDateIso: String, today: LocalDate): String` (`"Today"`, `"Yesterday"`, or `"22 Dec 2026"`) and `formatTime(epochMillis: Long, zoneId: ZoneId): String` (`"HH:mm"`).
  - `data class DateSection(val localDate: String, val label: String, val subtotalIdr: Long, val items: List<TransactionEntity>, val allSelected: Boolean)`
  - `data class MainUiState(val sections: List<DateSection>, val selectedIds: Set<Long>, val selectedTotalIdr: Long, val copyFormat: CopyFormat, val isListenerEnabled: Boolean, val unmatchedNotifications: List<UnmatchedNotificationEntity>)`
  - `MainViewModel`:
    - `val uiState: StateFlow<MainUiState>`
    - `fun setListenerEnabled(enabled: Boolean)`
    - `fun toggleSelection(id: Long)`
    - `fun toggleSelectAllForDate(localDate: String)`
    - `fun clearSelection()`
    - `fun buildCopyTotalText(): String`
    - `fun buildCopyBreakdownText(): String`
    - `fun deleteTransaction(id: Long)`
    - `fun undoDelete(id: Long)`
    - `fun addManualTransaction(merchant: String, amountInput: String, localDate: LocalDate, localTime: LocalTime): String?` (returns validation error message or `null` on success)
    - `fun setCopyFormat(format: CopyFormat)`
    - `fun clearUnmatchedLog()`

- [ ] **Step 1: Write failing unit tests in `MainViewModelTest.kt`**
  - Uses `UnconfinedTestDispatcher` / `MainDispatcherRule` with fake `TransactionRepository` & fake `CopyPreferences`:
    - Groups transactions by `localDate` descending, preserves item order descending, computes `subtotalIdr` per date, formats `Today` / `Yesterday` / `22 Dec 2026`.
    - `toggleSelection` selects and deselects across different dates; `selectedTotalIdr` updates accurately (`496_522L + 499_599L = 996_121L`).
    - `toggleSelectAllForDate` selects every item in that date without affecting selections on another date; calling it again when all items in that date are selected clears only that date.
    - `deleteTransaction(id)` calls `softDelete(id)`, removes ID from `selectedIds`, decrements `selectedTotalIdr`; `undoDelete(id)` restores item.
    - `buildCopyTotalText()` returns `"Rp996.121"` under `WITH_RP` and `"996121"` under `DIGITS_ONLY`.
    - `buildCopyBreakdownText()` returns lines in displayed order followed by `Total: Rp996.121`.
    - `addManualTransaction` rejects blank merchant, `"0"`, negative/non-numeric strings, and accepts `"150000"` or `"150.000"` (digits extracted safely) returning `null`.

- [ ] **Step 2: Run test to verify failure**
  - Run: `./gradlew :app:testDebugUnitTest --tests "com.hdhr.nibs.ui.MainViewModelTest"`
  - Expected: FAIL (unresolved symbols).

- [ ] **Step 3: Implement `DateLabelFormatter`, `MainUiState`, `MainViewModel`, Material 3 theme, Compose screens/dialogs/sheet, and `MainActivity`**
  - `Theme.kt`: Material 3 with `dynamicLightColorScheme` / `dynamicDarkColorScheme` on Android 12+ (`Build.VERSION_CODES.S`), clean purple-tinted light/dark fallback otherwise.
  - `MainActivity.kt`: `enableEdgeToEdge()`, creates `MainViewModel` via `ViewModelProvider.Factory` wired from `NibsApplication`, updates `setListenerEnabled` inside `Lifecycle.Event.ON_RESUME` observer.
  - `TransactionsScreen.kt`:
    - `Scaffold` with `TopAppBar` (`Nibs`, `+` Add manual, gear Settings), `SnackbarHost`.
    - Animated permission banner when `!uiState.isListenerEnabled` opening `NotificationAccessHelper.openNotificationListenerSettings(context)`.
    - Distinct empty states (permission missing vs waiting for Honest notifications).
    - `LazyColumn` with date headers (label, compact `Rp` subtotal, `Select all` / `Clear` text button), `SwipeToDismissBox` end-to-start delete with Undo snackbar, clickable transaction card with merchant, `HH:mm`, subtle `Manual` badge when `isManual`, exact `Rp` amount, and Material 3 `Checkbox`.
    - Animated floating bottom selection bar when `selectedIds.isNotEmpty()`: `"<count> selected · <Rp total>"`, primary **Copy** button, secondary **Copy list** button, and **Clear** (`Close`) icon button. Copies via `LocalClipboardManager` and displays snackbar confirmation.
  - `AddManualDialog.kt`: Material 3 `AlertDialog` with Merchant field, IDR Amount numeric field, Date & Time selectors (defaults to today/now, Android `DatePickerDialog` / `TimePickerDialog` or Material 3 pickers), inline validation error.
  - `SettingsSheet.kt`: `ModalBottomSheet` showing Notification Access status + button, Battery Optimization guidance + shortcut button, Copy format `SegmentedButton` / radio (`Rp996.121` vs `996121`), and Unmatched Honest Notifications section (up to 50 rows with per-row Copy button and Clear log button).

- [ ] **Step 4: Run full unit test suite and debug APK build**
  - Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug`
  - Expected: `BUILD SUCCESSFUL`, all unit tests pass.

- [ ] **Step 5: Verify merged manifest contains zero `INTERNET` permission**
  - Run: `rg -n "android.permission.INTERNET" app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml && exit 1 || echo "OK: no INTERNET permission"`
  - Expected: `OK: no INTERNET permission`.

- [ ] **Step 6: Commit**
  - Commit: `feat: add Material 3 Compose UI, ViewModel, manual entry, and settings sheet`.

---

### Task 6: Release Workflow, README, R8 Check & Publish `v0.1.0`

**Files:**
- Create: `.github/workflows/release.yml`
- Create: `README.md`

**Interfaces:**
- Consumes: `app/build.gradle.kts` signing variables (`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`, `REQUIRE_RELEASE_SIGNING`), GitHub Actions secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`).
- Produces: Signed `nibs-0.1.0.apk` attached to GitHub Release `v0.1.0` on `HDHR/Nibs`.

- [ ] **Step 1: Write `.github/workflows/release.yml` and `README.md`**
  - `.github/workflows/release.yml`:
    - Triggers: `push.tags: ['v*']` and `workflow_dispatch` (optional `tag` input defaulting to `v0.1.0`).
    - `permissions: contents: write`.
    - Validates all 4 secrets are non-empty (fails fast with clear message if missing).
    - Checks `gh release view "$TAG" --json assets --jq '.assets[].name'` and skips publishing (exits 0 with clear notice) if `nibs-${VERSION}.apk` already exists, never overwriting a published asset.
    - Sets up JDK 21 (`temurin`) and Android SDK (`android-actions/setup-android@v3`), decodes `KEYSTORE_BASE64` to `"$RUNNER_TEMP/nibs-release.jks"`, runs `./gradlew :app:testDebugUnitTest :app:assembleRelease` with `REQUIRE_RELEASE_SIGNING=true`, verifies merged release manifest has no `INTERNET` permission, renames `app/build/outputs/apk/release/app-release.apk` to `nibs-${VERSION}.apk`, publishes via `softprops/action-gh-release@v2`, and removes `"$RUNNER_TEMP/nibs-release.jks"` in `if: always()`.
  - `README.md`: short overview, privacy guarantees, keystore generation & GitHub Secrets instructions, local build & test commands, release tagging instructions.

- [ ] **Step 2: Validate workflow YAML and run R8 release build verification with a throwaway temp keystore**
  - Run: `python3 -c "import yaml; yaml.safe_load(open('.github/workflows/release.yml')); print('YAML OK')"`
  - Generate a throwaway test keystore under `/tmp/nibs-ci-check.jks` (never inside repo!), run `REQUIRE_RELEASE_SIGNING=true KEYSTORE_FILE=/tmp/nibs-ci-check.jks ... ./gradlew :app:assembleRelease`, confirm APK is produced and print its size (`ls -lh app/build/outputs/apk/release/app-release.apk`), check zero `INTERNET` permission in release merged manifest, then delete `/tmp/nibs-ci-check.jks` and `app/build/outputs/apk/release/app-release.apk`.
  - Expected: `YAML OK`, `BUILD SUCCESSFUL`, APK size printed, zero `INTERNET` permission, temp keystore deleted.

- [ ] **Step 3: Commit**
  - Commit: `ci: add signed GitHub Release workflow and README`.

- [ ] **Step 4: Push `main`, tag `v0.1.0`, push tag, and verify GitHub Actions release**
  - Run: `git push -u origin main && git tag -a v0.1.0 -m "Nibs v0.1.0" && git push origin v0.1.0`
  - Watch run via `gh run list -R HDHR/Nibs --limit 5` / `gh run watch` and verify `gh release view v0.1.0 -R HDHR/Nibs --json url,assets` shows `nibs-0.1.0.apk`.
  - Report the release URL (and APK size) back to the user!
