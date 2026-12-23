# Flutter Migration Plan (Sarim)

Status: draft for approval. Nothing in this plan has been started. Numbers below come from the current `main`; effort figures are rough estimates, not commitments.

## 1. Where we are

| Area | Size today |
| --- | --- |
| `shared/commonMain` (all shared logic and UI) | 78.9k lines, 172 files |
| - `data` (Room, repositories, sync, backup, link engine, insight engines) | 34.5k lines |
| - `ui` (206 composables: tabs, screens, components, shell) | 32.2k lines |
| - `viewmodel` (`SarimViewModel` 3.5k, `SarimMetricsEngine` 1.8k) | 5.7k lines |
| - `util` + `platform` + `security` | 6.5k lines |
| `app` (Android-only code) | 9.7k lines, 42 files |
| Tests: `commonTest` 12.1k lines / 60 files, `app/src/test` 9.2k lines / 44 files | 21.3k lines |

Room is at version 11 with 25 entities and 221 DAO operations. Cloud is Firestore over REST (no Firebase SDK in shared code). The app already ships on Android, Desktop and iOS through Compose Multiplatform, so Flutter replaces a working three-platform app. It is a rewrite, not a port.

## 2. Decision to confirm first

| Option | What it means | Cost | Verdict |
| --- | --- | --- | --- |
| A. Stay on Compose Multiplatform | No migration | none | Valid if the goal is only the new design |
| B. Flutter UI over the Kotlin core | Keep the 34k-line data layer in Kotlin, call it from Dart | Medium, but needs a Kotlin/Native bridge on iOS and Android and nothing on Windows | Not recommended: two toolchains forever |
| C. Full Dart rewrite, staged, with Kotlin kept as the test oracle | New `sarim_flutter/` app, same Firestore schema, same backup format | High | Recommended if Flutter is the goal |

Questions: (1) Is Flutter the goal itself, or the new design? (2) Which platforms must ship: Android only, or iOS and Windows too? (3) How many developers and by when?

## 3. Rules that must not change

These come from `docs/KMP_MIGRATION.md` and the code. They are the acceptance tests.

1. Firestore collections, fields and sync semantics stay byte-for-byte (`SarimFirestoreSchema`, pull mappers, outbox). The Flutter app uses the same REST calls, so the Kotlin app and the Flutter app can read the same cloud data.
2. `.gznd` v4 encrypted backups stay readable and writable (PBKDF2-HMAC-SHA512 + AES-256-GCM). The fixture is `app/src/test/resources/legacy_v4_fixture.gznd`.
3. The local database imports from Room v11 (all 25 entities) and keeps the same tombstone and recycle-bin behaviour.
4. Money, rounding (HALF_UP) and link-engine results are identical. Balances before and after migration must match to the paisa.
5. PDF statements and invoices keep the same layout (they are built from renderer-agnostic draw commands: `DocumentDrawCommands`, `StatementPdfLayout`, `InvoiceDrawLayoutBuilder`).

## 4. Technology mapping

| Today | Flutter |
| --- | --- |
| Compose Multiplatform, Material 3 | Flutter Material 3, custom theme from the new dark design |
| Room (v11) + bundled SQLite | Drift on SQLite, schema imported from v11 |
| `AppPrefs`, DataStore | `shared_preferences` plus a Drift key-value table |
| Ktor + Firestore REST (`SarimFirestoreRestClient`, 1.9k lines) | `dio` with the same REST calls and the same token refresh |
| `SarimViewModel` (one 3.5k-line class) | Riverpod notifiers split by feature |
| Compose navigation | `go_router` |
| Kotlin `Flow` | Dart `Stream` / Riverpod providers |
| `SarimJson`, `SarimUrlCodec`, `SarimNumberFormat` | `dart:convert` plus ported formatters with the golden tests |
| `PlatformCrypto` | `cryptography` or `pointycastle`, verified against the fixture |
| WorkManager (`PendingSyncWorker`, `BuyerInsightsWorker`) | `workmanager` plugin |
| Biometric unlock (`AppUnlock`) | `local_auth` |
| FCM push | `firebase_messaging` |
| CameraX, location, share, PDF export | `image_picker` / `camera`, `geolocator`, `share_plus`, `pdf` package |
| `SolarIcons` (1.5k lines of vectors), `SarimCharts` | SVG assets or icon font, `CustomPainter` or `fl_chart` |

## 5. The call card stays native

The call popup (`IncomingCallReceiver`, `CallOverlay`, `CallOverlayService`, `CallerScreeningService`, `CallRedirectionService`, `CallSummaryActivity`) cannot run through Flutter. It must show within about two seconds on a phone whose battery manager freezes background apps, and starting a Flutter engine on every call is too slow and fragile.

Plan: keep these classes as a small Kotlin Android module inside the Flutter app. Dart writes a read-only "caller index" table (phone number to ready-made card data, scoped by role) into the SQLite file after every change. The native service only reads that table and draws the card. No business logic runs at call time. This is also the only part that stays Android-only.

## 6. Phases

Each phase ends with a check that the Kotlin app and the Flutter app agree.

| Phase | Work | Exit check | Rough effort (1 dev) |
| --- | --- | --- | --- |
| 0. Harness | Create `sarim_flutter/`, a monorepo CI job, and a script that turns the Kotlin tests into JSON golden vectors (inputs and expected outputs) | Vectors generated for number format, UUIDs, JSON, link engine, crypto | 2 weeks |
| 1. Pure logic | Port `SarimNumberFormat`, `SarimUuid`, `SarimLinkEngine` (2.9k), formula engine, metrics engine (1.8k), insight engines, recycle-bin logic | All golden vectors pass in Dart | 8-10 weeks |
| 2. Local data | Drift schema from Room v11, migrations, DAO (221 operations), importer from the Android database file, `.gznd` backup read/write | Import a real backup: row counts and every balance match | 6 weeks |
| 3. Cloud sync | REST client, auth and token refresh, pull mappers, outbox, push, tombstones, uuid registry | Sync with a test Firestore project gives the same documents as the Kotlin app | 8 weeks |
| 4. State | Repositories and Riverpod notifiers replacing `SarimViewModel` and the two big repositories (6.7k + 5.1k) | Feature tests per notifier | 6 weeks |
| 5. UI | Shell, then Overview, Sales, Payments, Production, Factory, Calculator, Rep Sales, then the screen groups under `ui/screens`, in the new design | Every screen reached from the app shell; side-by-side checks against Compose screenshots | 16-20 weeks |
| 6. Platform features | Biometrics, push, workers, camera, share, PDF, the native call module (section 5) | Each Android-only feature in `app/src/main/.../util` has a Flutter equivalent | 4 weeks |
| 7. Release | Parallel run on your phone (read-only first), store release, optional iOS and Windows builds | One week of real use with zero balance differences | 4-6 weeks |

Total: about 54-62 developer-weeks for one developer, or about 8-9 months with two. Phases 1-3 can run in parallel with phase 5 design work.

## 7. Risks and how they are handled

| Risk | Handling |
| --- | --- |
| A rounding or link-engine difference changes a balance | Golden vectors from the Kotlin tests; a balance-diff report run on a real backup in phases 2 and 7 |
| Sync loses or duplicates records | Same REST calls and schema; test project first; never run both apps as writers against the real cloud at the same time |
| Backup compatibility breaks | The `.gznd` fixture must decrypt and re-encrypt identically before phase 2 closes |
| The call card gets slower or stops working | It stays native and reads a prepared table (section 5) |
| Scope grows while the old app also changes | Feature freeze on the Kotlin app except bug fixes after phase 3 starts |
| Double design work | Build the new dark design once, in Flutter, instead of restyling the Compose screens |

## 8. First two weeks (if approved)

1. Create `sarim_flutter/` with CI, lint and a test runner.
2. Add a Kotlin test that writes golden vectors as JSON, starting with `SarimNumberFormatGoldenTest`, `SarimJsonTest` and the backup-crypto contract.
3. Spike A: open a copy of the real Room v11 database from Dart (Drift) and read all 25 tables.
4. Spike B: decrypt `legacy_v4_fixture.gznd` in Dart and re-encrypt it so the Kotlin app opens it.
5. Spike C: sign in over REST, pull one collection and write one document.

If any spike fails, we stop before spending the remaining months.
