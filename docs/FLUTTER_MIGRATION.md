# Flutter Migration Blueprint - Gull & Zubair (Sarim)

Status: **proposal, nothing implemented.** Merged document: the owner's reference specification (Part B, from commit
`385ce8d`) plus the decision framework and an execution plan designed for **AI coding agents** (Parts A and C).
Written against the Kotlin tree at the commit that generated `docs/flutter/work-packages.json`.

| File | Purpose |
|---|---|
| `docs/FLUTTER_MIGRATION.md` | this document: decisions, reference spec, execution plan |
| `docs/flutter/AGENTS.md` | rules every agent must follow (read first), including Kotlin-to-Dart semantic traps |
| `docs/flutter/work-packages.json` | the task list: 60 work packages, every Kotlin source and test file assigned exactly once |
| `docs/flutter/PARITY.md` | how correctness is proven by machine: fixtures, exporter, runner, golden images |
| `docs/flutter/QUESTIONS.md` | open owner decisions and the agents' blocked-work log |
| `tools/flutter/gen_manifest.py` | regenerates / verifies the manifest (`--check` fails on unassigned files or a stale manifest) |
| `tools/flutter/status.py` | progress, gate state, and which work packages can run now |
| `tools/flutter/gen_barrels.py` | regenerates Dart barrel files so workers never edit them |

> **Execution environment.** Agents need a machine with the Flutter 3.x and Dart 3.x SDKs, the Android SDK, and (for
> iOS/macOS) Xcode. The current Kotlin authoring container has none of these. The rewrite also needs a green Kotlin CI
> baseline, because fixtures are generated from it.

---

# Part A - Decision, architecture decisions, invariants

## A1. Should we migrate at all?

The app is already cross-platform: Kotlin Multiplatform with Compose Multiplatform on Android, iOS, Windows, macOS and
Linux. Flutter adds no platform. The migration is a **rewrite of 95,713 Kotlin/Swift lines in 257 source files, plus 100
unique test files**, and it must reproduce accounting results exactly.

| Option | Meaning | Choose when |
|---|---|---|
| **A. Stay on KMP** | keep the current stack | no hard Flutter requirement; the team knows Kotlin |
| **B. Full Flutter rewrite** | this plan, executed by AI agents under human review | skills/hiring favour Dart, you want Flutter tooling, or a Flutter-only dependency is needed |
| **C. Flutter UI over the Kotlin core** | keep Kotlin engines, call them from Dart | not recommended: Kotlin/Native to Dart bridging is immature and keeps two toolchains |

AI execution changes the **cost shape**, not the risk: generating Dart is cheap; proving it is correct, reviewing UI,
and running a safe cutover are not. That is why this plan is built around machine-checkable parity (`PARITY.md`).
**Do not start Phase 1 until gate G0 (the spike) passes and a human decides go/no-go.** If G0 fails, stay on Option A;
the KMP app is untouched until cutover.

## A2. Architecture decisions (fixed so agents do not re-litigate them)

| # | Decision | Notes |
|---|---|---|
| D1 | State management: `flutter_riverpod` (`Notifier`/`AsyncNotifier`), `SarimViewModel` split by domain slice | WP-501 |
| D2 | Local DB: `drift` with table/column names and `PRAGMA user_version = 11` identical to Room v11; tests run on `sqlite3` FFI under plain `dart test` | in-place upgrade vs clean install is owner decision Q2; schema parity is required either way |
| D3 | Cloud transport: port `SarimFirestoreRestClient` / `CloudBackend` and use it on **all** platforms; SDKs only for push (`firebase_messaging`) and Google sign-in | one sync stack, matching the existing outbox/tombstone/patch-overlay protocol; the REST client already takes overridable origins for emulator tests. Confirm at G0 (Q7). To my knowledge `cloud_firestore` lacks Linux support, so a REST path would be needed there anyway; verify current plugin support. |
| D4 | Entities are plain immutable Dart classes in `sarim_core` (`freezed`), not drift row classes; drift tables map to them | engines never import drift, as in Kotlin. Generated `*.freezed.dart` files are committed; CI checks `build_runner` leaves no diff |
| D5 | `sarim_core` and `sarim_data` have no Flutter dependency | agents verify with `dart test`, no emulator |
| D6 | Money uses `double` exactly like Kotlin (no decimal package) and the ported `roundHalfUp` / `HALF_UP` formatter | parity requires bit-identical results |
| D7 | Targets: Android, iOS, Windows, macOS, Linux. No web | `Long` maps to 64-bit `int` |
| D8 | Names are preserved: Kotlin class/function names unchanged, files in `snake_case` | makes diffs and reviews mechanical |
| D9 | PDF: `pdf` package driven by the ported draw-command layouts; Urdu Nastaliq shaping verified by goldens | highest visual-risk area |
| D10 | Native Android call overlay/screening stays Kotlin (WP-901) behind a `MethodChannel` | no Flutter plugin exists for it |
| D11 | UI library: `package:material_ui` (and `cupertino_ui` if needed), Flutter >= 3.47. **Never** import `package:flutter/material.dart` or `cupertino.dart` | Flutter 3.47 deprecated the in-SDK Material/Cupertino; the new packages define their own `ThemeData`, `ColorScheme`, `TextTheme`, so the two sets of types cannot be mixed. Found when the first CI build failed `flutter analyze --fatal-infos` (see docs.flutter.dev breaking change "material-ui-and-cupertino-ui"). Every third-party UI package must be checked for material_ui support before use (WP-703 gate) |

Package layout (monorepo, created by WP-000):

```
packages/sarim_core   pure Dart: models, 25 entities, engines, insights, util, platform primitives
packages/sarim_data   pure Dart + drift: db, backup, remote (REST), repositories
packages/sarim_pdf    pure Dart + pdf: document/invoice/statement layouts
packages/sarim_ui     Flutter: theme, components
apps/sarim            Flutter app: state, navigation, shell, tabs, screens, platform plugins
android_native/       Kotlin: call overlay/screening, installer, integrity (bridged)
parity/               fixtures, datasets, goldens, runner (PARITY.md)
```

## A3. Invariants that must survive

1. Existing installs keep working: same Android `applicationId` (`com.gullzubair.sarim`), same signing key.
2. Firestore collections, fields and the single-record sync rules (B4) stay identical; old and new clients must sync the same account side by side.
3. `.gznd` v4 backups stay byte-compatible (B5, golden fixture `legacy_v4_fixture.gznd`).
4. Every money/ledger/balance result equals the Kotlin result; display rules (no Rs prefix, no +/- signs) are unchanged.
5. Statement and invoice layouts are unchanged (draw commands are renderer-agnostic and ported 1:1).

---

# Part B - Reference specification (owner's blueprint)

Sections B1-B9 are the owner's blueprint (commit `385ce8d`), with three edits: the Firebase row in B2 now follows
decision D3, B3 records the residual risk of the deliberate `9->10` migration gap, and the original roadmap moved into
Part C (its gate tests are kept in C2).

### B1. Current Project Snapshot

| Module / Source Set | Files | Notes |
| --- | ---: | --- |
| `shared/src/commonMain` | 172 Kotlin files (~78,928 lines) | Pure cross-platform business logic, data layer, sync, AI engines, PDF draw layouts, and Compose UI |
| `shared/src/iosMain` | 18 Kotlin files | UIKit, CoreGraphics PDF, CoreLocation, LocalAuth, PHPicker, Keychain, Ktor Darwin |
| `shared/src/jvmCommonMain` | 7 Kotlin files | Shared Android/Desktop JVM clock, crypto, lock, OkHttp client, file security, app updater |
| `shared/src/desktopMain` | 2 Kotlin files | Bundled SQLite Room driver + desktop platform bridges |
| `shared/src/androidMain` | 1 Kotlin file | Android platform bridge |
| `app/src/main/java` | 42 Kotlin files | Thin Android host + OS-only call overlay/screening, FCM, WorkManager, camera, APK updater |
| `desktopApp/src/main/kotlin` | 12 Kotlin files | Desktop shell, tray icon, file dialogs, AWT PDF/PNG renderer, audio chimes |
| `iosApp/` | SwiftUI wrapper | Hosts `MainViewController` + `IosBridges.swift` (`NWPathMonitor`, `BGAppRefreshTask`) |

#### `commonMain` Layer Sizing

| Package (`shared/src/commonMain/kotlin/com/example/`) | Files | Lines | Migration Priority |
| --- | ---: | ---: | --- |
| `data/model` | 5 | 1,616 | Phase 1 |
| `platform` | 8 | 1,334 | Phase 1 |
| `security` | 1 | 77 | Phase 1 |
| `data/local` | 10 | 2,476 | Phase 2 |
| `data/backup` | 7 | 1,669 | Phase 2 |
| `data/remote` | 13 | 6,008 | Phase 3 |
| `data/repository` | 23 | 20,881 | Phase 3 |
| `data/ai` | 5 | 1,847 | Phase 4 |
| `util` | 33 | 5,085 | Phase 4 |
| `viewmodel` | 6 | 5,707 | Phase 4 |
| `ui/theme` | 3 | 526 | Phase 5 |
| `ui/navigation` | 3 | 509 | Phase 5 |
| `ui/components` | 30 | 9,125 | Phase 5 |
| `ui/shell` | 5 | 1,730 | Phase 5 |
| `ui/tabs` | 7 | 8,724 | Phase 6 |
| `ui/screens` | 12 | 11,614 | Phase 6 |

App identity to preserve in Flutter (`android/app/build.gradle*` & `ios/Runner`):
- **Android `applicationId`**: `com.gullzubair.sarim` (`minSdk = 30`, `targetSdk = 36`, `versionName = "1.0"`)
- **Display Name**: `Gull & Zubair`
- **Deep link hosts** (password reset): `gull-and-zubair-3207d.firebaseapp.com`, `gull-and-zubair-3207d.web.app`, `calculator-fabd3.firebaseapp.com`, `calculator-fabd3.web.app` (paths: `/__/auth/action`, `/__/auth/links`, `/reset-password`) and custom scheme `sarim://auth`, `sarim://reset-password`.
- **Backup file associations**: `.gznd`, `.GZND`, `.gnzd`, `.GNZD`, `.gznd.bin`, MIME `application/x-gznd-backup` & `application/octet-stream`.


### B2. Recommended Flutter Stack Mapping

| Current KMP / Android | Flutter / Dart Equivalent |
| --- | --- |
| Kotlin Coroutines & `StateFlow` | Dart `async`/`await`, `Stream`, `flutter_riverpod` (or `bloc`) |
| `SarimViewModel` | Riverpod `AsyncNotifier` / `StateNotifier` split by domain slice |
| Room KMP v11 (`SarimDatabase`) | `drift` + `sqlite3_flutter_libs` (SQLite schema v11 parity) |
| DataStore / `AppPrefs` / `IosPrefs` / `DesktopPrefs` | `shared_preferences` + `flutter_secure_storage` (for lock secrets / tokens) |
| Ktor (`SarimFirestoreRestClient`) on iOS/Desktop + Firebase Android SDK (`AndroidFirebaseGateway`, `FirebaseSyncManager`) | **Decision D3 (Part A):** port the REST client with `dio`/`http` and use it on **every** platform; `firebase_messaging` for push; `google_sign_in` plus the REST `signInWithIdp` exchange for Google sign-in. Do not use `cloud_firestore` for sync. |
| `kotlinx.serialization` / `SarimJson` | `json_serializable` / `freezed` (keep lenient `num`/`bool`/`parseEpoch` helpers matching `SarimFirestoreSchema`) |
| `Navigation Compose` / `SarimRoutes` | `go_router` |
| `PlatformCrypto` (PBKDF2-SHA512 + AES-256-GCM) | `cryptography` (pure Dart + native acceleration) |
| `DocumentDrawCommands` / `StatementPdfLayout` / `InvoiceDrawLayoutBuilder` | `pdf` + `printing` (or Skia/Canvas `PictureRecorder` → PNG for WhatsApp day invoices) |
| `Coil` / Skia photo rendering | `cached_network_image` + `image` (resize max 1280px, JPEG 75% quality) |
| In-app photo picker (`PHPicker` / `PickVisualMedia`) | `image_picker` (zero broad storage permissions) |
| File pick/save (`.gznd` backups, exports) | `file_picker` + `share_plus` + `path_provider` |
| Biometrics / Face ID / Touch ID / passcode | `local_auth` |
| GPS / address geocoding | `geolocator` + `geocoding` (IP fallback on desktop) |
| OSM route map (`SarimOsmMapCard`) | `flutter_map` + `latlong2` |
| Charts (`SarimCharts`) | `fl_chart` |
| External links (`wa.me`, `tel:`, maps) | `url_launcher` |
| Connectivity monitor | `connectivity_plus` |
| Local notifications | `flutter_local_notifications` |
| Background sync / buyer insights | Android/iOS `workmanager` (plus iOS `BGAppRefreshTask`) |
| Desktop tray (`SystemTray`) | `tray_manager` + `window_manager` |
| Desktop sound chime | `audioplayers` |


### B3. Local Database Schema (Room v11 → Drift SQLite)

Port all **25 tables** from `shared/src/commonMain/kotlin/com/example/data/local/SarimEntities.kt` and `SarimDatabase.kt` (`SCHEMA_VERSION = 11`):

1. `schema_version` (`SchemaVersionEntity`)
2. `kv_store` (`KvStoreEntity`)
3. `ndapp_outbox` (`NdappOutboxEntity`) — persistent offline sync outbox
4. `stores` (`StoreEntity`)
5. `inventory` (`RawMaterialEntity`)
6. `raw_material_distributions` (`RawMaterialDistributionEntity`)
7. `raw_material_purchases` (`RawMaterialPurchaseEntity`)
8. `formulas` (`FormulaEntity`)
9. `factory` (`FactoryBatchEntity`)
10. `production` (`ProductionEntryEntity`)
11. `customers` (`CustomerEntity`)
12. `sales` (`SaleTransactionEntity`)
13. `entities` (`PaymentEntityRecord`)
14. `transactions` (`PaymentTransactionEntity`)
15. `expenses` (`ExpenseRecordEntity`)
16. `returns` (`ReturnLogEntity`)
17. `daily_ledger` (`DailyLedgerEntity`)
18. `calculator` (`CalculatorSettlementEntity`)
19. `stock_transfers` (`StockTransferEntity`)
20. `payment_transfers` (`PaymentTransferEntity`)
21. `saved_mix_calcs` (`SavedMixCalcEntity`)
22. `pending` (`ApprovalRequestEntity`)
23. `app_accounts` (`AppAccountEntity`)
24. `deletions` (`DeletionTombstoneEntity`)
25. `photos` (`PhotoRecordEntity`)

#### Migration History (`SarimMigrations.kt`)
- Migrations `3→4`, `4→5`, `5→6`, `6→7`, `7→8`, `8→9`, and `10→11` exist.
- **`9→10` is intentionally absent** (repository history starts at v10; v9 databases fall back to destructive reset + Firestore re-sync).
- Because a Flutter rewrite normally installs as a fresh app (or upgrades `com.gullzubair.sarim` on Android), decide whether you need Room→Drift in-place SQLite upgrade compatibility:
  - If upgrading existing Android installs **in place**, keep the exact SQLite DB file name, table names, column names/types, and `PRAGMA user_version = 11`.
  - Otherwise, start clean at Drift schema v11 and hydrate from Firestore / `.gznd` v4 backup.
- **Residual risk of the deliberate `9->10` gap:** a v9 device with unsynced local edits loses them on upgrade. Owner decision Q2 (see `docs/flutter/QUESTIONS.md`); the Dart port must behave exactly like Kotlin here (reset, then re-sync).
- **Default (decision D2):** match Room v11 exactly regardless, because backup/restore and the sample-database parity test need it anyway.


### B4. Firestore Schema & Single-Record Sync Invariants

Preserve exact collection names and field codecs from `shared/src/commonMain/kotlin/com/example/data/remote/SarimFirestoreSchema.kt`:

#### Collections under `users/{wsUid}/`
- **Record collections (`RECORD_COLLECTIONS`, 13)**:
  `production`, `sales`, `calculator`, `rep`, `clients`, `customers`, `transactions`, `entities`, `inventory`, `factory`, `returns`, `expenses`, `vendor_distributions`
- **Gated collections (`GATED_COLLECTIONS`)**: Same 13 collections — non-admin writes go to `pending/{collection}__{docId}` for approval.
- **Supporting collections & config singletons**:
  `pending`, `deletions` (90-day tombstone expiry), `photos` (doc ID = URL-safe Base64 without padding of the photo key, e.g. `prod:{id}:{idx}`), `stores`, `formulas`, `daily_ledger`, `categories`, `field_expense_categories`, `commission_categories`, `settings`.

#### Critical Single-Record Sync Rules (Do NOT Regress)
Every save action writes **only its single canonical original document** to Firestore. Everything derived is recomputed locally on-device with `syncPending = false` and **zero outbox writes**:

1. **Local reconciliation (`SarimLocalReconciler.reconcileAllLocal`)** runs after pulls and local edits in this exact order:
   1. `FormulaUnitsReconciler.reconcile` (formula unit pools)
   2. `reconcileSupplierPayablesCore` (FIFO settlement between purchase lots + `PAYMENT_IN` credits and `PAYMENT_OUT` payments)
   3. `reconcileRawMaterialsCore` (material stock, weighted `avgCostPerKg`, pending payables)
   4. `reconcileDistributionBuyerRowsCore` (raw material distribution buyer ledger rows)
   5. `reconcileSettlementProjectionsCore` (calculator settlement delivery/rep-sale/return projections)
   6. `reconcileCustomerStatsCore` (customer debt & totals, including `expiredValue` and `isRepReturn`)
   7. `reconcileEntityBalancesCore` (entity live balances)
2. **Single-doc transfers**:
   - Stock transfer writes ONE doc: `production/{transfer.id}` with `isTransfer: true`, `transferDirection: "pair"`. Pull mappers must still understand legacy split OUT/IN pairs (`transferDirection: "out" | "in"`).
   - Payment transfer writes ONE doc: `transactions/{transfer.id}` with `type: "TRANSFER"`, `isTransfer: true`, `transferDirection: "pair"`. Pull mappers must still read legacy split OUT/IN pairs.
3. **Local-only ledger projections (`SarimLinkEngine.entityLedgerTransactions`)**:
   - Purchase lot projection prefix: `lot_proj_`
   - Payment transfer OUT projection prefix: `trf_out_`
   - Payment transfer IN projection prefix: `trf_in_`
   - Preserve these prefixes and route Edit/Delete back to the canonical purchase lot, distribution, or payment transfer record.
4. **Full-pull deletion safety**:
   - Do not delete local single-doc transfers when `it.id` is present in `remoteIds`.
   - Do not delete local-only derived projections (`ms_*`, `returnEntryId`, `transferSaleId`).
5. **Lenient type decoding**: Reuse helpers equivalent to `parseEpoch`, `num`, `str`, `bool`, and `mapEditHistoryFromRemote` so legacy docs, ISO strings, numbers, and Firestore `Timestamp`s all round-trip safely.
6. **Daily ledger doc**: Exclude `isTabOwnedLedgerRow` entries when serializing the `daily_ledger` singleton document.


### B5. Encrypted Backup Format (`.gznd` v4)

Implement `SarimBackupCrypto` byte-identically so existing backups restore cleanly:

```text
"GZND_ENC_V4" (11 bytes ASCII)
| SHA-256(uid) (32 bytes)
| salt (32 bytes random)
| iv (12 bytes random)
| AES-256-GCM ciphertext + 16-byte authentication tag (128-bit tag)
```

- **Key derivation**: `PBKDF2-HMAC-SHA512`
  - Password bytes: `UTF-8(email.toLowerCase().trim() + ":" + password + ":" + uid)`
  - Iterations: `210,000`
  - Derived key length: `32` bytes (256-bit)
- **Error codes to preserve**: `WRONG_ACCOUNT` (constant-time SHA-256 UID mismatch), `WRONG_CREDENTIALS` (GCM auth tag failure), `INVALID_FORMAT` (header/min-length check).
- **Golden test fixture**: Copy `app/src/test/resources/legacy_v4_fixture.gznd` into Flutter `test/fixtures/` and assert byte-exact decryption in `flutter test`.


### B6. Navigation & Screen Map (`SarimRoutes.kt`)

#### Primary Tabs (Bottom Nav / Navigation Rail on wide screens)
- `dashboard` (`OverviewTab`)
- `production` (`ProductionTab`)
- `sales` (`SalesTab`)
- `calculator` (`CalculatorTab`)
- `factory` (`FactoryTab`)
- `payments` (`PaymentsTab`)
- `rep_sales` (`RepSalesTab`)
- Plus primary drawer/hub destination: `ledger` (`DailyLedgerScreen`)

#### Standalone & Parameterized Sub-Screens
- `settings`, `approvals`, `stock_transfer`, `payment_transfer`, `formula_store`, `backup_restore`, `recycle_bin`, `database_structure`, `sound_haptics`, `app_accounts`, `store_manager`, `zakat_calculator`, `close_financial_year`
- `add_entity?entityId={id}`
- `add_raw_material?materialId={id}`
- `distribute_raw_material?materialId={id}`
- `formula_edit?formulaId={id}`
- `batching?savedId={id}`
- `batch_correction?savedId={id}`
- `customer_details/{customerId}`, `customer_edit?customerId={id}`
- `rep_customer_details/{customerId}`, `rep_customer_edit?customerId={id}`
- `entity_details/{entityId}`
- `expense_details/{expenseName}`

Shell screens to port first: `SplashScreen`, `AuthScreen`, `AppShell` (adaptive mobile bottom bar / desktop rail), `NavigationDrawer`, global overlays (`InvoiceShareHost`, `PasswordResetDialog`, `FailedOpsDialog`, `GlassAlertDialog`, `FullScreenPhotoViewer`).


### B7. Assets, Fonts, and Document Rendering

Copy directly from `shared/src/commonMain/composeResources/` into Flutter `assets/` and declare in `pubspec.yaml`:

- **Drawable**: `brand_logo.jpg`
- **Fonts (9 TTFs)**:
  - `plus_jakarta_sans.ttf` (primary UI)
  - `manrope.ttf`
  - `fraunces_semibold.ttf`
  - `playfair_display.ttf`
  - `cinzel.ttf`
  - `ibm_plex_mono_medium.ttf`, `ibm_plex_mono_semibold.ttf`, `jetbrains_mono.ttf` (numeric/ledger figures)
  - `noto_nastaliq_urdu.ttf` (Urdu WhatsApp/PDF/invoice rendering — verify RTL shaping & HarfBuzz layout in Flutter `pdf` or render Urdu text via Flutter `ParagraphBuilder` → PNG when exporting image invoices)

Port renderer-agnostic layout specs directly: `DocumentDrawCommands.kt`, `StatementPdfLayout.kt`, `InvoiceDrawLayoutBuilder.kt`, `InvoiceLayoutSpec.kt`, `StatementTextBuilder.kt`, and `SarimProductionCaptions` (captioned production photos).


### B8. Native Platform Bridges & OS-Only Features

Keep these in Flutter `MethodChannel` / native plugin code per platform:

#### Android (`android/`)
These have **no cross-platform Flutter plugin** and must be preserved as native Kotlin services/receivers wired via `MethodChannel`:
- **Caller Summary Overlay & Screening**: `CallOverlay.kt`, `CallOverlayService.kt`, `CallSummaryActivity.kt`, `CallerScreeningService.kt`, `CallRedirectionService.kt`, `IncomingCallReceiver.kt`, `CallDiagnostics.kt` (permissions: `READ_PHONE_STATE`, `READ_CALL_LOG`, `PROCESS_OUTGOING_CALLS`, `READ_CONTACTS`, `SYSTEM_ALERT_WINDOW`, `USE_FULL_SCREEN_INTENT`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`)
- **In-app camera overlay**: `InAppCameraOverlay.kt` (can alternatively use Flutter `camera` plugin)
- **APK self-updater**: `AndroidUpdatePlatform.kt` + `REQUEST_INSTALL_PACKAGES` + `FileProvider`
- **FCM push notifications**: `SarimMessagingService.kt` (via `firebase_messaging` + native channel `approvals`)
- **WorkManager workers**: `PendingSyncWorker.kt`, `BuyerInsightsWorker.kt`
- **Integrity guard**: `AndroidIntegrityGuard.kt`

#### iOS (`ios/`)
- `BGAppRefreshTask` wake-ups for background sync & buyer insights
- Extra ~30s `beginBackgroundTask` on entering background
- Keychain storage (`flutter_secure_storage`), Face ID / Touch ID (`local_auth`), Apple Maps URL scheme (`https://maps.apple.com/?ll=...`)
- No call overlay/screening or APK updater on iOS (same as current KMP build)

#### Desktop (Windows / Linux / macOS)
- System tray (`tray_manager`) keeping sync & alerts running when window closes
- Approximate IP geolocation fallback (`SarimIpLocationProvider`)
- Local `exports/` & `backups/` folders with owner-only file permissions (`OwnerFilePermissions`)
- Firebase REST + auth session persistence (if official `cloud_firestore` desktop plugin isn't enabled for Linux)


### B9. Security & Networking Checklist

- Block cleartext HTTP (`usesCleartextTraffic="false"` on Android, ATS enforced on iOS).
- Disable automatic OS backup (`android:allowBackup="false"`).
- Configure real SHA-256 certificate pins (see `docs/CERT_PINNING.md`) for:
  - `api.github.com` (in-app update checks)
  - `sarim-push.3mahmoodkhan.workers.dev` (push worker)
- Lock secrets: verify offline passwords using the same hash codec (`SarimLockSecretCodec.kt`) stored in OS keystore/Keychain.
- Photo compression parity: max `1280px` longest side, JPEG `75%` quality, stored as `data:image/jpeg;base64,...` or uploaded to `photos/{base64UrlKey}`.
- Never request `READ_EXTERNAL_STORAGE`, `READ_MEDIA_IMAGES`, or `READ_MEDIA_VIDEO`; always use system photo/file pickers.



---

# Part C - Execution plan for AI agents

## C1. How the work is organised

- **60 work packages (WPs)** in `docs/flutter/work-packages.json`. Each lists its Kotlin sources, the Dart files to
  create, the tests to port, dependencies, and a status. 257 of 257 source files and 125 of 125 test files are assigned
  (`gen_manifest.py --check` enforces it).
- **Dispositions:** `PORT` (rewrite in Dart), `NATIVE_KEEP` (stays Kotlin, 3 work units), `REPLACED` (a plugin or the Dart
  runtime replaces it; port the behaviour, not the file).
- **Chunks:** files over 1,200 lines (`SarimRepository` 6.7k, `SarimSyncAndBackupRepository` 5.1k, `SarimViewModel` 3.5k,
  `SarimLinkEngine` 2.9k, and others) are pre-split at function boundaries into chunks of at most ~700 lines, so one
  chunk fits one agent session. There are 50 chunks.
- **About 152 worker sessions** (125 of them ports) plus an equal number of independent review sessions.
- **Dependency cycles** exist (for example entities and utilities, repository and link engine). The manifest records
  `co_dependent_with`, and `AGENTS.md` section 3 defines the stub rule that resolves them.
- Tests: 125 Kotlin test files, 100 unique (the rest are `app/src/test` copies of `shared/commonTest` tests), 6 are Android scaffolding
  that is not ported. Each WP owns the tests that exercise its layer last, so a WP is `done` only when its tests pass.

## C2. Phases and gates

Gates are listed in the manifest with machine-readable criteria; `status.py` refuses to schedule a phase until the
gates it requires have `passed: true`. Human sign-off is required at G0, G2, G4, G6, G8, G9.

| Phase | Work packages | Requires | Gate | Gate evidence (summary) | Owner's named gate tests |
|---|---|---|---|---|---|
| P0 Spike and decision | WP-000..002 | none | G0 (human) | parity runner works; `.gznd` fixture decrypts; drift opens a real Room v11 file; link-engine slice matches fixtures; Overview tab golden within 2%; Firebase SDK vs REST differences documented; agent throughput measured | |
| P1 Primitives, models, crypto | WP-101..103 | G0 | G1 | Kotlin CI green at fixture commit; all P1 fixtures/tests pass; `roundHalfUp` edge fixtures | `SarimNumberFormatGoldenTest`, `SarimJsonTest`, `SarimUrlCodecTest`, `PlatformTimeIsoTest`, decrypt `legacy_v4_fixture.gznd` |
| P2 Database and backup | WP-201, 202 | G1 | G2 (human) | Room v11 sample opens both ways; migration tests; backup round-trips with Kotlin; in-place decision recorded | backup export/import round trip, legacy backup guard |
| P3 Pure engines | WP-301..309 | G1 | G3 | every engine fixture and test passes; reconciler runs the 7 steps in order | `SarimLiveEntityBalancesTest`, `SarimZakatEngineTest`, `AuditAndBusinessInsightTest`, `CallerLookupTest` |
| P4 Cloud schema, sync, repositories | WP-401..404 | G2, G3 | G4 (human) | wire fixtures incl. legacy split transfers; repository and sync scenarios; emulator convergence with the Kotlin client | `SarimSingleRecordInvoiceParityTest`, `SarimSingleRecordSyncTest`, `SarimFullCycleMathFixesTest`, `SarimCompleteKeyDeletionAuditTest`, `SarimIdTrackingTest`, `DeltaSyncEngineTest` |
| P5 App state | WP-501, 502 | G4 | G5 | state tests; headless boot on the seeded dataset gives the Kotlin metrics snapshot | |
| P6 Documents and rendering | WP-601 | G3 | G6 (human) | draw-command fixtures exact; PDF goldens incl. Urdu | `StatementData` tests |
| P7 UI foundation | WP-701..704 | G3 | G7 | routes equal `SarimRoutes`; component goldens; deep links | |
| P8 Tabs and screens | WP-801..819 | G5, G6, G7 | G8 (human) | all screens done; goldens within 2% or approved; human visual sign-off | |
| P9 Native bridges, packaging, cutover | WP-901..906 | G4 | G9 (human) | no `STUB(`; per-OS checklist; in-place upgrade test from the last KMP release; shadow period with no data diff; owner sign-off | side-by-side sync check against a staging Firebase account |

Parallelism: P2 and P3 run in parallel after G1; P6 and P7 in parallel after G3; P9 native bridges can begin after G4.

## C3. What a green WP means (evidence, not opinion)

All commands in `AGENTS.md` section 6 pass: manifest check, `dart format`, `dart analyze --fatal-infos`, `dart test`
for touched packages, parity runner with zero skipped/zero failing cases for the WP's suites, and no `STUB(` left in
its files. The PR reports pass counts. A separate reviewer agent re-runs them and checks the semantic-trap table.

## C4. Human review points

Humans do not read 95k lines. They review: the G0 go/no-go; the schema and upgrade decision (G2); sync behaviour (G4);
PDF/Urdu output (G6); side-by-side screenshots of every screen (G8); the cutover (G9). Each gate has a short evidence
report generated by the parity runner and the golden-diff tool, which is what makes this reviewable.

## C5. Effort model

- Roughly 152 worker sessions of up to ~700 lines, plus independent reviews, plus rework for failed parity.
- Wall-clock is set by human review capacity (Q6), golden-image triage, the shadow period (at least one accounting
  period), and store/installer rollout, not by code generation. Planning range **5 to 9 months** with parallel agents and
  a part-time reviewer; this is an assumption.
- **G0 replaces the assumption with data:** measured lines ported per session, first-pass parity rate, and review time per
  PR. Re-plan with those numbers before committing to Phase 1.

## C6. Risks

| Risk | Impact | Mitigation |
|---|---|---|
| Silent semantic drift (rounding, remainder, sort stability, int width) | wrong balances | semantic-trap table in `AGENTS.md`; edge-value fixtures; independent reviewer |
| Agent "improves" or refactors logic | divergence from Kotlin | prime directive; port tests 1:1; reviewer diff; KOTLIN-QUIRK log |
| Weakened tests or widened tolerances to get green | false confidence | fixtures read-only and regenerated only from Kotlin; tolerances copied, never widened |
| Fixtures generated from a buggy or failing Kotlin test | encodes a bug | G1 requires Kotlin CI green first |
| Context limits on giant files | partial or inconsistent ports | pre-split chunks, stub rule, one chunk per PR |
| Hallucinated or unsafe packages | broken or insecure build | pin versions in `pubspec.lock`, verify each package on pub.dev, no new packages without orchestrator approval |
| Existing user data lost on upgrade | critical | drift matches Room v11; in-place upgrade test from the last KMP release; `.gznd` export fallback; v9 gap is deliberate and tested |
| Sync divergence between old and new clients | duplicate/missing records | REST client parity (D3); emulator convergence test; shadow period |
| SDK vs REST behaviour on Android differs from assumption | sync bugs | G0 task documents `AndroidFirebaseGateway` behaviour before any sync port |
| Urdu Nastaliq shaping in PDF/image output | visibly wrong invoices | dedicated goldens in G6 |
| Headless Compose rendering crashes (Skiko `sksl_shared`) | no reference screenshots | render on macOS/Windows or GPU-capable runner; evaluated in G0 |
| Two code bases during transition | slower fixes | feature freeze after G3 (C7); bug fixes regenerate fixtures |
| Android-only services cannot be Dart | scope | keep native (WP-901), bridge via MethodChannel |

## C7. Rollback and freeze policy

- The KMP app remains shippable and released until G9. Nothing in the Flutter work edits production Kotlin.
- After G3 begins: Kotlin changes are bug fixes only. Each fix must regenerate the affected fixtures
  (`PARITY.md` section 8), which automatically re-opens the matching Dart WPs.
- Cutover is staged (internal, then percentage rollout) and keeps the KMP build as the rollback target for at least one
  accounting period; the `.gznd` backup path works in both directions.

## C8. Open questions

See `docs/flutter/QUESTIONS.md` (Q1-Q8). Q1, Q3, Q4, Q6 and Q7 must be answered before G0 is reviewed.

## C9. Debug release channel (no repository secrets)

Pushing to any `flutter/**` branch runs `.github/workflows/flutter-debug.yml`, which verifies the manifest and the Firebase
options, analyzes and tests the four packages, the parity runner and the app, builds a debug APK, and publishes it as the
prerelease `flutter-debug-<branch>`. It uses **no repository secrets**:

- Firebase client config: committed `apps/sarim/config/firebase/google-services.json` (identifiers, not credentials);
  `tools/flutter/gen_firebase_options.py` turns it into `lib/firebase_options.dart` and rejects a package mismatch.
- Signing: committed `apps/sarim/config/android/debug.keystore` (standard `android` debug password, SHA-1
  `8D:4A:6A:41:26:60:1F:0E:B8:85:A6:D4:DA:72:7C:5A:B6:B9:B0:40`), installed to `~/.android/` so every build has the same
  signature. It is debug-only; never reuse it for a release key.
- Publishing: the automatic `github.token` with `contents: write`.
- Debug package id `com.sarim.dealersapp` (the id in that config) installs side by side with the real app
  (`com.gullzubair.sarim`) and talks only to the Firebase project in the config, never to production data.
  Google sign-in will not work until the SHA-1 above is added to that Firebase project.
- The release pipeline (`release.yml`) and Kotlin CI keep using their secrets for production signing; both now ignore
  Flutter/docs-only changes (`paths-ignore`).

## C10. First actions

1. Make Kotlin CI green (fixtures cannot be exported from failing tests).
2. Provision an agent environment with the Flutter/Dart/Android SDKs and a macOS runner for iOS and golden rendering.
3. Run `WP-000` (workspace, CI, parity runner skeleton), then `WP-001` (Kotlin exporter) and `WP-002` (spike), using
   `python3 tools/flutter/status.py --next` to schedule.
4. Answer owner questions Q1-Q8 as far as possible; review the G0 evidence and decide go/no-go.
