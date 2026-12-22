# PARITY.md - how the Dart rewrite is proven equal to the Kotlin app

Agents cannot judge correctness by reading code. Correctness is **machine-checked**: the Kotlin app produces golden
outputs, the Dart port must reproduce them exactly. This file specifies the fixtures, the exporter (built in WP-001),
the Dart runner, and the UI screenshot process.

Fixtures are generated from Kotlin, committed under `parity/`, and treated as read-only by Dart workers.

## 1. Fixture kinds

| Kind | Proves | Produced from | Consumed by |
|---|---|---|---|
| **function** | a pure function returns the same value | Kotlin tests + exporter calls | WP-101..103, 301..309, 601 |
| **scenario** | a sequence of repository operations yields the same table contents | Kotlin tests against `InMemorySarimDao` | WP-403, 404, 306 |
| **dataset** | both apps start from identical data | seeded `InMemorySarimDao` -> JSON | UI goldens, metrics, insights |
| **wire** | a Firestore document maps to the same entity and back | `SarimFirestoreSchema` / pull mappers | WP-401, 402 |
| **crypto** | `.gznd` v4 bytes decrypt identically, errors match | `legacy_v4_fixture.gznd` + generated cases | WP-101, 202 |
| **db-file** | a real Room v11 SQLite file opens and reads | Kotlin desktop build with bundled SQLite | WP-201 |
| **sync** | two clients converge on one account | Firebase emulator, Kotlin + Dart clients | WP-402, 404 (gate G4) |
| **golden-image** | a screen looks the same | Compose Desktop rendering at fixed size | WP-703..704, 801..819 (gate G8) |

## 2. File format (function, scenario, wire, crypto)

One JSON file per case at `parity/fixtures/<suite>/<case>.json`:

```json
{
  "schema": 1,
  "suite": "linkengine.partyBalance",
  "case": "rep_customer_with_expired_credit",
  "kotlin_commit": "<sha the fixture was generated at>",
  "source": { "file": "shared/src/commonMain/kotlin/com/example/data/repository/SarimLinkEngine.kt", "symbol": "partyBalance" },
  "input":    { "...": "typed values, see encoding below" },
  "expected": { "...": "..." },
  "compare":  { "mode": "exact", "tolerance": 0.0, "unordered_paths": [] }
}
```

Encoding rules (identical on both sides):

- `Double`: JSON number using the shortest round-trip representation. `NaN`, `Infinity`, `-Infinity` as the strings
  `"NaN"`, `"Infinity"`, `"-Infinity"`. Compare with `==` unless the fixture declares `tolerance`; the Kotlin test's own
  tolerance is copied into the fixture, never widened.
- `Long`/`Int`: JSON integer; a `Long` with absolute value above 2^53 is a string. Epoch times are milliseconds.
- `String`: UTF-8 as is. `null` is `null`; absent optional fields are omitted on both sides.
- Collections keep Kotlin order. A path listed in `unordered_paths` is compared as a multiset (only where the Kotlin
  source itself documents no order).
- Enums and sealed types: their Kotlin `name` plus a `"_type"` discriminator.
- Entities: field names exactly as in `SarimEntities.kt`.

### Canonicalizer for generated ids and timestamps

Scenario fixtures run repository code that mints random ids and reads the clock. Both sides pass the produced rows
through the same canonicalizer before comparing:

1. Walk the structure in a fixed order (table name, then row order by primary key as stored, then field order).
2. Replace every value that is (a) a primary key or foreign key minted during the scenario, or (b) a UUID-shaped string,
   by `id#<n>` where `<n>` is the order of first appearance. Equal ids get equal placeholders, so link structure is compared.
3. Replace fields on the mask list (`createdAt`, `updatedAt`, `deletedAt`, `lastModified`, `syncedAt`, and the
   `editHistory[].at` entries) by `ts#` unless the scenario set the date explicitly through its inputs.

The canonicalizer is specified here and implemented twice (Kotlin exporter, `parity/lib/canonicalize.dart`); a shared
test vector in `parity/fixtures/_canonicalizer/` keeps the two in sync.

## 3. Exporter (WP-001, Kotlin, test-only)

- Location: `shared/src/desktopTest/kotlin/com/example/parity/` (`Parity.kt`, `Canonicalizer.kt`). Production code is
  never modified.
- API: `Parity.record(suite: String, case: String, source: String, input: JsonElement, expected: JsonElement)`.
  It writes only when the Gradle property `-Pparity.export=true` is set, to `shared/build/parity/<suite>/<case>.json`.
- Existing tests are instrumented by adding `Parity.record(...)` calls next to their assertions, so every asserted
  value becomes a fixture. This reuses the cases the team already trusts (about 23k lines of tests).
- Export run: `./gradlew :shared:desktopTest -Pparity.export=true`, then `python3 tools/flutter/sync_fixtures.py`
  copies `shared/build/parity` into `parity/fixtures` and stamps `kotlin_commit`.
- Because commonTest tests use `InMemorySarimDao`, scenario fixtures need no database.

### Suites to export (each is a WP exit criterion)

| Suite | Kotlin source | Existing tests to instrument | Owner WP |
|---|---|---|---|
| `numberformat.*` | `SarimNumberFormat`, `SarimFormat` | `SarimNumberFormatGoldenTest`, `SarimDigitGroupingTest` | 101, 103 |
| `json`, `urlcodec`, `time.*` | `SarimJson`, `SarimUrlCodec`, `PlatformTime` | `SarimJsonTest`, `SarimUrlCodecTest`, `PlatformTimeIsoTest` | 101 |
| `lock.secret` | `SarimLockSecretCodec` | lock/security tests | 102 |
| `phone.*`, `geo`, `txorder`, `costindex` | utilities | `PhoneNumbersExtractTest`, `TxOrderOpeningTest`, `SarimCostIndexTest` | 103 |
| `backup.crypto`, `backup.restore` | `SarimBackupCrypto`, restore logic | `SarimBackupCryptoContractTest`, `LegacyBackupGuardTest`, `SarimYearCloseMergeTest` | 202 |
| `linkengine.*` | `SarimLinkEngine` | `SarimLiveEntityBalancesTest`, `SarimLedgerBalanceTest`, `SarimLinksAndGuardsTest`, `SarimStandardAccountingTest` | 301 |
| `formula.*`, `pool.*`, `units.*` | formula engines | `SarimFormulaEngineTest`, `SarimFormulaPoolTest` | 302 |
| `zakat.*` | zakat engine | `SarimZakatEngineTest`, `SarimZakatPeriodTest`, `SarimZakatRulesVerificationTest` | 303 |
| `summary.*`, `stock.*` | summaries | `SarimStoreSummaryTest`, `SarimStockCheckTest`, `SarimStoreDayBreakdownTest` | 304 |
| `recycle.*`, `overlay.*` | recycle/patch | `RecycleBinGroupingTest`, `RecycleBinDetailsTest`, `SarimRecycleBinLifecycleTest` | 305 |
| `reconcile.*` | `SarimLocalReconciler` | `SarimSalesCalcReconciliationTest`, `SarimSettlementAlignmentTest`, `SarimOldDebtRepairTest` | 306 |
| `audit.*`, `insight.*` | `data/ai` | `AuditAndBusinessInsightTest`, `BuyerInsightEngineTest` | 307 |
| `metrics.snapshot` | `SarimMetricsEngine` | dataset-driven (new) | 308 |
| `wire.<collection>` | schema + pull mappers | `SarimAuditAndSyncRoundTripTest`, `SarimSingleRecordSyncTest`, `DeltaSyncEngineTest` | 401 |
| `scenario.repository.*` | `SarimRepository` | `SarimFullCycleMathFixesTest`, `SarimPaymentsTest`, `SarimIdTrackingTest`, `SarimPartialEditSyncTest` | 403 |
| `scenario.sync.*` | sync repo | `SarimSyncAndAccountsUnitTest`, `SarimCompleteKeyDeletionAuditTest` | 404 |

The Kotlin test suite must be green before any fixture is exported. **Never export fixtures from a failing test**:
the fixture would encode a bug. Gate G1 therefore starts with "Kotlin CI green on the commit the fixtures are
generated from".

Many tests exist in two places (`app/src/test` and `shared/src/commonTest`). The manifest lists the copy to port in
`ports_tests` and the others under `duplicate_tests_do_not_port`; port exactly one.

## 4. Dart runner (WP-000 skeleton, extended by every WP)

```
parity/
  fixtures/<suite>/<case>.json      generated, read-only
  datasets/<name>.json              seeded data shared by both apps
  db/room_v11_sample.db             Room v11 file produced by the Kotlin desktop build
  goldens/<screen>@<size>.png       reference screenshots from Kotlin
  lib/canonicalize.dart
  lib/compare.dart                  deep equality with tolerance and unordered paths
  handlers/<suite>.dart             one registered handler per suite, written by the owning WP
  runner.dart                       dart run parity/runner.dart --suite linkengine.* --wp WP-301
```

A handler receives `input`, calls the ported Dart function, and returns the value compared with `expected`. Output:
per-suite pass/fail counts, first failing path with expected and actual, exit code 0 only if all pass. CI runs the
whole runner and publishes a table, which is the evidence reviewers check at each gate.

Rules: a WP is not `done` until its suites have **zero skipped and zero failing** cases, and every ported Kotlin
test file has a Dart counterpart with the same test names.

## 5. UI golden screenshots (gate G8)

Pixel parity between Compose and Flutter cannot be exact; it is reviewed, not asserted to zero.

1. Seed `parity/datasets/*.json` into the Kotlin desktop app (via an `InMemory`/test database) and render each screen
   with Compose's offscreen scene at fixed logical sizes: phone `390x844`, tablet `834x1194`, desktop `1280x800`; light
   and dark where the app has both. Output `parity/goldens/<screen>@<size>.png`.
2. Flutter: `testWidgets` + `matchesGoldenFile` with the same dataset, sizes and the same bundled TTFs
   (`plus_jakarta_sans`, `noto_nastaliq_urdu`, mono fonts) so text metrics match.
3. A diff report (side-by-side and highlighted) is produced per screen. Automatic rule: fail above 2% differing
   pixels or any text overflow; everything else goes to a human at G8.
4. Known risk: the Kotlin build notes record a Skiko headless crash (`sksl_shared` SIGABRT) in the Linux container, so
   golden rendering may need a macOS/Windows runner or a GPU-capable Linux runner.
5. Urdu (Nastaliq) shaping gets its own goldens (invoice and statement PDFs rasterised) because it is the most likely
   place for a visible difference.

## 6. Database file parity (WP-201)

- Kotlin produces `parity/db/room_v11_sample.db` with seeded data in all 25 tables.
- The drift database must open it unchanged, read every table, report `PRAGMA user_version = 11`, and keep Room's
  `room_master_table` identity hash intact (or the WP-201 notes must record the decision made at gate G2).
- Reverse check: a database written by Dart is opened by the Kotlin desktop build in a test, and all DAO reads succeed.
- v9 and v10 databases: the Kotlin `SarimMigrationsTest` cases become Dart migration tests. The `9->10` step is
  intentionally absent in Kotlin (v9 databases reset and re-sync); the Dart port must behave the same.

## 7. Sync convergence test (gate G4)

Uses the Firebase Auth + Firestore emulators. The Kotlin REST client already takes overridable origins
(`firestoreOrigin`, `identityToolkitOrigin`, `secureTokenOrigin`), so the Dart port keeps the same three constructor
parameters. Script: two clients (one Kotlin desktop test harness, one Dart) each make a defined edit sequence offline,
then sync; the final Firestore documents and both local databases must match the expected snapshot. Cases: create,
edit, delete, restore from recycle bin, single-document transfers, legacy split transfer pairs, tombstones, outbox retry
after failure, concurrent edits to one record, daily-ledger singleton document.

## 8. Maintenance

When Kotlin behaviour changes before cutover, regenerate the affected fixtures, bump `kotlin_commit`, and the Dart port
of that area becomes `todo` again in the manifest. `python3 tools/flutter/gen_manifest.py --check` and the runner
make drift visible instead of silent.
