# Flutter Migration Plan (`SarimUl`)

Status: **proposal, nothing implemented.** Written against `main` at `a3d0b43`.
Estimates are rough planning numbers, not commitments; Section 9 says what would firm them up.

## 1. Where we are today

The app is already cross-platform. It is Kotlin Multiplatform with Compose Multiplatform UI, shipping to Android, iOS, Windows, macOS and Linux from one code base.

| Layer | Location | Size |
|---|---|---|
| Shared logic + UI | `shared/src/commonMain` | 172 files, ~78.9k lines |
| UI (tabs / screens / components) | `ui/` | ~29.5k lines (7 tabs, 12 screen files, 30 component files) |
| Repositories + engines | `data/repository` | ~20.9k lines |
| Cloud sync (Firestore REST, schema, mappers) | `data/remote` | ~6.0k lines |
| ViewModels | `viewmodel` | ~5.7k lines |
| Room database (v11) | `data/local` | 25 entities, ~196 queries |
| Backup (`.gznd` v4) | `data/backup` | ~1.7k lines |
| iOS actuals / Swift bridge | `shared/src/iosMain`, `iosApp` | ~2.8k lines |
| Android-only shell | `app/` | ~9.7k lines |
| Desktop shell | `desktopApp/` | ~4.8k lines |
| Tests | commonTest, desktopTest, app/test | ~23.4k lines, 122 files |

Useful facts for a port:

- **Firebase is accessed over REST** (`SarimFirestoreRestClient`, `CloudBackend`), not through the Firebase SDK. The sync and auth logic is plain HTTP + JSON and is portable.
- The money, ledger, link and zakat math is pure Kotlin with no platform APIs (enforced by `:shared:checkCommonMainImports`). It is the most valuable and the most dangerous part to port.
- PDF output is already renderer-agnostic (`DocumentDrawCommands`, `StatementPdfLayout`, `InvoiceDrawLayoutBuilder`).

## 2. Decide first: should we migrate?

Flutter is not adding a platform here; every target is already covered. A migration is a **rewrite of ~95k lines plus ~23k lines of tests**, so it needs a reason that outweighs that cost.

| Option | What it means | When it makes sense |
|---|---|---|
| **A. Stay on KMP** | Keep fixing CI, tests and features | Team knows Kotlin; no hard Flutter requirement |
| **B. Full Flutter rewrite** (this plan) | Re-implement UI, logic, data layer in Dart | Hiring/skills favour Dart, you want Flutter's UI tooling and hot reload, or a Flutter-only dependency is needed |
| **C. Flutter UI over the Kotlin core** | Keep the Kotlin engines, call them from Flutter | Not recommended: Kotlin/Native to Dart bridging is immature, and it keeps both toolchains |

Go/no-go gates are in Section 8. **Do not start Phase 2 until the Phase 0 spike passes.**

## 3. Invariants that must survive the move

Taken from `KMP_MIGRATION.md` and the current code:

1. **Existing installs keep their data.** The Android package id and signing key stay the same so the Flutter build installs as an update. The local SQLite file must open without loss (Section 6).
2. **Firestore collections, fields and document shapes stay identical**: `sales`, `transactions`, `entities`, `daily_ledger`, `stores`, `formulas`, `deletions`, and the rest of the `COL_*` set in `SarimFirestoreSchema.kt`. Old and new clients must be able to sync against the same cloud data during rollout.
3. **`.gznd` v4 encrypted backups stay byte-compatible** (PBKDF2-HMAC-SHA512 + AES-256-GCM); `legacy_v4_fixture.gznd` is the contract.
4. **All money, rounding, ledger and balance results are identical** to the Kotlin implementation, including `HALF_UP` formatting and the "no Rs prefix, no +/- sign" display rules.
5. **Statement and invoice PDFs keep their layouts.**

## 4. Technology mapping

| Today (KMP) | Flutter equivalent | Notes |
|---|---|---|
| Compose Multiplatform + Material 3 | Flutter widgets + Material 3 | Full UI rewrite; no code reuse |
| `ViewModel` + `StateFlow` | Riverpod (`Notifier`/`AsyncNotifier`) | `SarimViewModel` is ~5.7k lines; split by feature while porting |
| Room (v11) | `drift` | Schema must match Room's tables exactly |
| `ktor` + hand-written REST client | `dio` or `http` | Port `SarimFirestoreRestClient` and the value codec 1:1 |
| `SarimJson`, `kotlinx.serialization` | `dart:convert` | Simpler in Dart |
| `kotlinx-datetime`, `PlatformTime` | `intl` + `timezone` | Verify date-boundary behaviour (day cutoffs, locale `en_US_POSIX`) |
| `PlatformCrypto` | `cryptography` (or `pointycastle`) | Must pass the `.gznd` fixture |
| `expect/actual` seams | Interfaces + conditional imports | One platform interface per `platform/*.kt` file |
| `DocumentDrawCommands` PDF layouts | `pdf` + `printing` | Port the layout builders; compare rendered pages |
| Coil image loading | `cached_network_image` | |
| Navigation | `go_router` | |
| iOS Keychain / Android Keystore | `flutter_secure_storage` | Replaces `IosKeychain` and `IosAuthSessionStore` |
| FCM service | `firebase_messaging` | |
| WorkManager workers | `workmanager` | |
| CameraX overlay | `camera` | |
| Play Services location | `geolocator` | |
| APK/desktop self-updater | Custom (HTTP download + install) | No Flutter built-in; Android install needs native code |
| Swift `IosBridges.swift` | Removed | Dart packages replace it |

## 5. Target structure

A monorepo with plain-Dart packages so the engines can be tested without Flutter:

```
sarim_flutter/
  packages/
    sarim_core/      pure Dart: models, SarimLinkEngine, formula, zakat, metrics, number formatting
    sarim_data/      drift database, repositories, Firestore REST client, sync, backup crypto
    sarim_pdf/       statement / invoice / report layouts
    sarim_ui/        theme, shared components
  apps/
    sarim/           the Flutter app (Android, iOS, Windows, macOS, Linux)
  android_native/    Kotlin: call overlay, call screening (cannot be Dart; see below)
  parity/            golden fixtures exported from the Kotlin tests
```

**Android-only features stay native.** `CallOverlay`, `CallOverlayService`, `CallSummaryActivity`, `CallerScreeningService` and `IncomingCallReceiver` are OS-level services. In Flutter they remain Kotlin code in the Android host, reached through platform channels. They sit inside the ~9.7k-line `app/` module, and that native code does not go away.

## 6. Data and sync migration

**Local database.** The Flutter app should open the existing Room SQLite file, not start empty.

- Define drift tables to match Room v11 table and column names, types and indices. Compare against Room's generated schema.
- Room stores an identity hash in `room_master_table`. Decide whether the Flutter app reads and rewrites it, or runs a one-time versioned upgrade of its own.
- **Known gap to fix before migrating anything:** `SarimDatabaseProvider` registers `MIGRATION_3_4` to `MIGRATION_8_9` and `MIGRATION_10_11` but **has no `MIGRATION_9_10`**, and uses `fallbackToDestructiveMigration(true)`. A device still on v9 would silently lose its local data on upgrade. Close this in the KMP app first; the Flutter port must not inherit it.
- Fallback path: export a `.gznd` backup from the old app and import it in the new one. Keep this as the documented manual route either way.

**Cloud.** Because sync is REST against unchanged collections, old and new clients can run side by side. The sync rules that were just worked on (one synced document per transfer, tombstones, outbox, patch overlay, mirror repair) are the subtle part and need the strongest parity tests.

## 7. Phases

Effort assumes 3 to 4 engineers who already know Dart and Flutter. Totals are in Section 9.

**Phase 0: Spike and decision (3 to 4 weeks).**
Port `SarimLinkEngine` partial balances, `SarimNumberFormat`, `SarimBackupCrypto` and one screen (Overview tab). Open a real Room v11 database from drift. Sync one collection against a Firestore emulator.
*Exit:* parity harness runs, `.gznd` fixture decrypts, a real DB opens, UI effort per screen is measured. This is the go/no-go point.

**Phase 1: Parity harness (2 to 3 weeks).**
Instrument the Kotlin tests to dump inputs and expected outputs as JSON into `parity/`. Build the Dart runner that replays them. From here every ported function is checked against Kotlin output, not against a human reading of the code.
*Exit:* fixtures for formatting, link engine, metrics, zakat, formula, backup, Firestore codec.

**Phase 2: Core engines in pure Dart (8 to 10 weeks).**
`SarimLinkEngine` (2.7k lines), `SarimMetricsEngine`, formula and pool engines, zakat, stock and store summaries, recycle bin grouping, patch overlay, audit engine, formatting.
*Exit:* all fixtures green; the audit and money tests ported.

**Phase 3: Data layer (6 to 8 weeks).**
drift schema (25 entities, ~196 queries), repositories (`SarimRepository` ~6.8k lines, `SarimSyncAndBackupRepository` ~5k lines), local reconciler, failed-ops queue, backup service and crypto.
*Exit:* repository tests pass on a copy of a real production database; backups round-trip with the Kotlin app both ways.

**Phase 4: Cloud sync (5 to 6 weeks).**
Firestore REST client, value codec, schema and pull mappers, auth, outbox, tombstones, UUID registry, login rate limiter.
*Exit:* a Flutter client and a Kotlin client edit the same account against the emulator and converge, including delete/restore and offline edits.

**Phase 5: UI (16 to 22 weeks, can overlap Phase 4).**
In this order: shell, theme and navigation; Overview; Sales and Rep Sales; Payments; Calculator; Factory and Production; customer, entity and expense detail; ledger; records; transfers and approvals; settings and admin; zakat. Port components first (30 files, ~9k lines).
*Exit:* each tab passes a side-by-side screenshot review and its ported widget tests.

**Phase 6: Platform features (6 to 8 weeks).**
Push notifications, background work, camera, location and route pins, PDF generation and sharing, self-update, secure storage, call overlay bridge on Android, desktop windowing.
*Exit:* feature checklist per platform signed off.

**Phase 7: Build, signing and release pipeline (3 to 4 weeks).**
Replace `android-ci.yml` and `release.yml` with Flutter equivalents: analyze, test, Android APK/AAB with the existing keystore and `google-services.json`, iOS archive, Windows installer, macOS app, Linux package. Keep the "latest" release channel behaviour and updater compatibility.

**Phase 8: Beta, shadow run and cutover (6 to 8 weeks).**
Internal beta on the same cloud accounts, then staged rollout. Keep the KMP app shippable until the Flutter build has run a full accounting period without a mismatch.

## 8. Go/no-go gates

| Gate | Pass condition |
|---|---|
| After Phase 0 | Real Room v11 file opens; `.gznd` fixture decrypts; parity harness works; per-screen effort is within 25% of the estimate |
| After Phase 2 | 100% of golden fixtures match, no tolerance changes needed |
| After Phase 4 | Two-client convergence test passes, including deletes and offline edits |
| Before cutover | No data diff over a full accounting period in shadow mode; backups restore both ways |

If a gate fails, stop and stay on Option A. The KMP app is untouched until cutover.

## 9. Effort and what would firm it up

Run strictly in sequence, Phases 0 to 8 add up to about 65 weeks. UI, sync and platform work can overlap, which brings it to **roughly 9 to 14 months with 3 to 4 engineers**. The basis is about 95k Kotlin lines plus 23k lines of tests, ported at an assumed 400 to 600 reviewed lines per engineer-week. The Phase 0 spike replaces that guess with measured numbers.

## 10. Risks

| Risk | Impact | Mitigation |
|---|---|---|
| Money or ledger results drift from Kotlin | Wrong balances for real customers | Parity fixtures from the Kotlin tests; no tolerance changes without review |
| Existing user data lost on upgrade | Critical | Fix `MIGRATION_9_10` first; test on real DB copies; keep `.gznd` export as the fallback |
| Sync divergence between old and new clients | Duplicate or missing records | Two-client emulator tests; shadow period; keep the sync rules documented and tested |
| Android-only features cannot be Dart | Scope growth | Keep them native and bridge via platform channels |
| `SarimViewModel` and repositories are very large (5.7k and 6.8k lines) | Porting mistakes | Split by feature during the port, add tests before moving each piece |
| Updater and signing break in-place upgrades | Users stranded on the old app | Same package id and keystore; test the upgrade from the last KMP release |
| Two code bases to maintain during the transition | Slower fixes | Freeze new features on KMP once Phase 3 starts; bug fixes only |

## 11. Open questions for the owner

1. What is driving the move to Flutter (team skills, hiring, UI velocity, a required package)? This decides Option A vs B.
2. Is the iOS app live with users, or only Android and Desktop today?
3. Which platforms are must-have at first release: Android only, or all five?
4. How many installs have local data not yet in the cloud? That sets how strict the on-device migration test must be.
5. Can feature work on the KMP app pause or slow during Phases 3 to 8?
6. Who owns the call-overlay features, and do they need to stay in the first Flutter release?

## 12. First two weeks

1. Get CI green on the KMP app. It is the baseline for every fixture, so the failing Android unit tests need resolving first.
2. Add `MIGRATION_9_10` and replace the destructive fallback with a real upgrade path.
3. Create the `parity/` exporter for number formatting, link engine and backup crypto.
4. Run the Phase 0 spike and report the measured numbers against Section 9.
