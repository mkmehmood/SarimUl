# Flutter Migration Blueprint — Gull & Zubair (Sarim)

This document maps the existing Kotlin Multiplatform + Compose Multiplatform codebase (`~95,224` lines of Kotlin) to a Flutter/Dart implementation while keeping **100% wire compatibility** with the existing SQLite data model, Firestore collections, single-record sync protocol, and `.gznd` v4 encrypted backups.

> **Why this is a guide, not an in-place rewrite:** This build container does not include the Flutter or Dart SDKs and only builds Kotlin/Gradle/Compose projects. Execute the migration on a workstation (or CI runner) with Flutter 3.x, Dart 3.x, Android SDK, and (for iOS/macOS builds) Xcode 16+.

---

## 1. Current Project Snapshot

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

### `commonMain` Layer Sizing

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

---

## 2. Recommended Flutter Stack Mapping

| Current KMP / Android | Flutter / Dart Equivalent |
| --- | --- |
| Kotlin Coroutines & `StateFlow` | Dart `async`/`await`, `Stream`, `flutter_riverpod` (or `bloc`) |
| `SarimViewModel` | Riverpod `AsyncNotifier` / `StateNotifier` split by domain slice |
| Room KMP v11 (`SarimDatabase`) | `drift` + `sqlite3_flutter_libs` (SQLite schema v11 parity) |
| DataStore / `AppPrefs` / `IosPrefs` / `DesktopPrefs` | `shared_preferences` + `flutter_secure_storage` (for lock secrets / tokens) |
| Ktor (`SarimFirestoreRestClient`) + Firebase Android SDK | `firebase_core`, `firebase_auth`, `cloud_firestore`, `firebase_messaging`, `google_sign_in` (plus REST fallback via `dio`/`http` on Linux/Windows desktop) |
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

---

## 3. Local Database Schema (Room v11 → Drift SQLite)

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

### Migration History (`SarimMigrations.kt`)
- Migrations `3→4`, `4→5`, `5→6`, `6→7`, `7→8`, `8→9`, and `10→11` exist.
- **`9→10` is intentionally absent** (repository history starts at v10; v9 databases fall back to destructive reset + Firestore re-sync).
- Because a Flutter rewrite normally installs as a fresh app (or upgrades `com.gullzubair.sarim` on Android), decide whether you need Room→Drift in-place SQLite upgrade compatibility:
  - If upgrading existing Android installs **in place**, keep the exact SQLite DB file name, table names, column names/types, and `PRAGMA user_version = 11`.
  - Otherwise, start clean at Drift schema v11 and hydrate from Firestore / `.gznd` v4 backup.

---

## 4. Firestore Schema & Single-Record Sync Invariants

Preserve exact collection names and field codecs from `shared/src/commonMain/kotlin/com/example/data/remote/SarimFirestoreSchema.kt`:

### Collections under `users/{wsUid}/`
- **Record collections (`RECORD_COLLECTIONS`, 13)**:
  `production`, `sales`, `calculator`, `rep`, `clients`, `customers`, `transactions`, `entities`, `inventory`, `factory`, `returns`, `expenses`, `vendor_distributions`
- **Gated collections (`GATED_COLLECTIONS`)**: Same 13 collections — non-admin writes go to `pending/{collection}__{docId}` for approval.
- **Supporting collections & config singletons**:
  `pending`, `deletions` (90-day tombstone expiry), `photos` (doc ID = URL-safe Base64 without padding of the photo key, e.g. `prod:{id}:{idx}`), `stores`, `formulas`, `daily_ledger`, `categories`, `field_expense_categories`, `commission_categories`, `settings`.

### Critical Single-Record Sync Rules (Do NOT Regress)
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

---

## 5. Encrypted Backup Format (`.gznd` v4)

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

---

## 6. Navigation & Screen Map (`SarimRoutes.kt`)

### Primary Tabs (Bottom Nav / Navigation Rail on wide screens)
- `dashboard` (`OverviewTab`)
- `production` (`ProductionTab`)
- `sales` (`SalesTab`)
- `calculator` (`CalculatorTab`)
- `factory` (`FactoryTab`)
- `payments` (`PaymentsTab`)
- `rep_sales` (`RepSalesTab`)
- Plus primary drawer/hub destination: `ledger` (`DailyLedgerScreen`)

### Standalone & Parameterized Sub-Screens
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

---

## 7. Assets, Fonts, and Document Rendering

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

---

## 8. Native Platform Bridges & OS-Only Features

Keep these in Flutter `MethodChannel` / native plugin code per platform:

### Android (`android/`)
These have **no cross-platform Flutter plugin** and must be preserved as native Kotlin services/receivers wired via `MethodChannel`:
- **Caller Summary Overlay & Screening**: `CallOverlay.kt`, `CallOverlayService.kt`, `CallSummaryActivity.kt`, `CallerScreeningService.kt`, `CallRedirectionService.kt`, `IncomingCallReceiver.kt`, `CallDiagnostics.kt` (permissions: `READ_PHONE_STATE`, `READ_CALL_LOG`, `PROCESS_OUTGOING_CALLS`, `READ_CONTACTS`, `SYSTEM_ALERT_WINDOW`, `USE_FULL_SCREEN_INTENT`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`)
- **In-app camera overlay**: `InAppCameraOverlay.kt` (can alternatively use Flutter `camera` plugin)
- **APK self-updater**: `AndroidUpdatePlatform.kt` + `REQUEST_INSTALL_PACKAGES` + `FileProvider`
- **FCM push notifications**: `SarimMessagingService.kt` (via `firebase_messaging` + native channel `approvals`)
- **WorkManager workers**: `PendingSyncWorker.kt`, `BuyerInsightsWorker.kt`
- **Integrity guard**: `AndroidIntegrityGuard.kt`

### iOS (`ios/`)
- `BGAppRefreshTask` wake-ups for background sync & buyer insights
- Extra ~30s `beginBackgroundTask` on entering background
- Keychain storage (`flutter_secure_storage`), Face ID / Touch ID (`local_auth`), Apple Maps URL scheme (`https://maps.apple.com/?ll=...`)
- No call overlay/screening or APK updater on iOS (same as current KMP build)

### Desktop (Windows / Linux / macOS)
- System tray (`tray_manager`) keeping sync & alerts running when window closes
- Approximate IP geolocation fallback (`SarimIpLocationProvider`)
- Local `exports/` & `backups/` folders with owner-only file permissions (`OwnerFilePermissions`)
- Firebase REST + auth session persistence (if official `cloud_firestore` desktop plugin isn't enabled for Linux)

---

## 9. Security & Networking Checklist

- Block cleartext HTTP (`usesCleartextTraffic="false"` on Android, ATS enforced on iOS).
- Disable automatic OS backup (`android:allowBackup="false"`).
- Configure real SHA-256 certificate pins (see `docs/CERT_PINNING.md`) for:
  - `api.github.com` (in-app update checks)
  - `sarim-push.3mahmoodkhan.workers.dev` (push worker)
- Lock secrets: verify offline passwords using the same hash codec (`SarimLockSecretCodec.kt`) stored in OS keystore/Keychain.
- Photo compression parity: max `1280px` longest side, JPEG `75%` quality, stored as `data:image/jpeg;base64,...` or uploaded to `photos/{base64UrlKey}`.
- Never request `READ_EXTERNAL_STORAGE`, `READ_MEDIA_IMAGES`, or `READ_MEDIA_VIDEO`; always use system photo/file pickers.

---

## 10. Phased Migration Roadmap & Verification Gates

1. **Phase 0 — Bootstrap**: Run `flutter create --org com.gullzubair sarim_flutter` on a machine with Flutter 3.x. Copy fonts, `brand_logo.jpg`, and `legacy_v4_fixture.gznd`. Configure Firebase (`google-services.json`, `GoogleService-Info.plist`) and deep-link intent filters.
2. **Phase 1 — Core Primitives & Crypto**: Port `platform/*`, `data/model/*`, `SarimLockSecretCodec`, and `SarimBackupCrypto`.
   - *Gate*: Decrypt `legacy_v4_fixture.gznd` and match `SarimNumberFormatGoldenTest`, `SarimJsonTest`, `SarimUrlCodecTest`, and `PlatformTimeIsoTest`.
3. **Phase 2 — Database & Backup Service**: Define all 25 Drift tables matching Room v11. Port `SarimBackupService`, `SarimBackupRestoreLogic`, `LegacyBackupGuard`, and `SarimYearCloseMerge`.
   - *Gate*: Round-trip backup export/import + legacy backup guard tests pass.
4. **Phase 3 — Firestore Sync & Local Engines**: Port `SarimFirestoreSchema`, `SarimFirestorePullMappers`, `SarimFirestoreRestClient`, `SarimSyncAndBackupRepository`, `SarimLinkEngine`, `SarimLocalReconciler`, `SarimRecycleRestoreEngine`, `SarimFormulaEngine`, `SarimZakatEngine`, `SarimRepository`.
   - *Gate*: Port and pass golden equivalents of `SarimSingleRecordInvoiceParityTest`, `SarimSingleRecordSyncTest`, `SarimLiveEntityBalancesTest`, `SarimFullCycleMathFixesTest`, `SarimCompleteKeyDeletionAuditTest`, `SarimIdTrackingTest`, `SarimZakatEngineTest`, and `DeltaSyncEngineTest`.
5. **Phase 4 — Insights, Formatting & State**: Port `data/ai/*` (`BuyerInsightEngine`, `BusinessInsightEngine`, `DataAuditEngine`), `util/*` (`CallerLookup`, `StatementData`, PDF/invoice layout specs), and Riverpod state notifiers mirroring `SarimViewModel`.
   - *Gate*: Port and pass `CallerLookupTest`, `AuditAndBusinessInsightTest`, and `StatementData` tests.
6. **Phase 5 — Design System, Navigation & Core Shell**: Port theme tokens (`ui/theme/*`), `go_router` routes matching `SarimRoutes`, shared components (`LedgerSummaryCard`, `AccordionHistory`, `GlassAlertDialog`, `SarimCharts`, `SarimOsmMapCard`, `PhotoAttachmentBar`), and `SplashScreen` / `AuthScreen` / `AppShell`.
7. **Phase 6 — Tabs & Detail Screens**: Port the 7 operational tabs + `DailyLedgerScreen` + all standalone/detail screens. Verify invoice/statement/photo sharing parity on Android, iOS, and Desktop.
8. **Phase 7 — Native Platform Bridges & Cutover**: Attach Android caller-summary Kotlin services, FCM, WorkManager, and APK updater via `MethodChannel`; wire iOS `BGAppRefreshTask` and desktop tray. Run side-by-side sync verification against a staging Firebase account before switching `com.gullzubair.sarim` releases.
