# AGENTS.md - rules for AI agents rewriting Sarim in Flutter

Read this fully before touching any work package. It is written for autonomous coding agents (and the humans who
supervise them). The blueprint is `docs/FLUTTER_MIGRATION.md`; the task list is `docs/flutter/work-packages.json`;
how correctness is proven is `docs/flutter/PARITY.md`.

## 0. Prime directive

**Port behaviour, do not improve it.** This is accounting software. A "cleaner" rewrite that changes a rounding step,
a sort order or a guard is a bug, even if the Kotlin looks wrong. Correctness means: for the same inputs the Dart code
produces the same outputs as the Kotlin code, checked by machine (parity fixtures + ported tests), not by reading.

If the Kotlin looks buggy, port it faithfully, add `// KOTLIN-QUIRK: <what and why>`, and log it in
`docs/flutter/QUESTIONS.md`. The owner decides whether to fix it later, in Kotlin and Dart together.

## 1. Environment requirements

- Flutter 3.x stable and Dart 3.x installed (pin the exact versions in `.tool-versions` at WP-000). The Kotlin
  authoring container has **no** Flutter SDK; do not start a Dart work package without one. If `dart --version` fails, stop.
- Python 3 (for `tools/flutter/*.py`), Git, and network access to pub.dev.
- Never commit secrets: `google-services.json`, `GoogleService-Info.plist`, keystores, tokens. They are CI secrets.
- Never edit files under `shared/`, `app/`, `desktopApp/`, `iosApp/` except in WP-001 (Kotlin parity exporter) and
  only by adding exporter code. The Kotlin app stays shippable until cutover (gate G9).

## 2. The loop for one work package

1. Pick a WP: `python3 tools/flutter/status.py --next` (lists WPs whose `depends_on` are all `done`).
2. Set its `status` to `in_progress` in `work-packages.json`; branch `flutter/<wp-id>` (chunk: `flutter/<wp-id>-c<n>`).
3. Read the WP's `kotlin_sources` fully (or the assigned `chunks` range only). Read its `ports_tests`.
4. Write the Dart at `dart_targets`. Same class and function names as Kotlin (files `snake_case.dart`, symbols unchanged).
5. Port the WP's `ports_tests` to `test/` mirroring the target path. A ported test must keep every assertion and
   every tolerance. Do not delete or weaken an assertion to make it pass.
6. Run the verification commands (section 6). Everything must be green.
7. Set `status: done`, commit, open a PR. One WP (or one chunk) per PR. Never mix WPs.
8. If blocked, set `status: blocked`, add a `notes` line and an entry in `docs/flutter/QUESTIONS.md`, and stop that WP.
   Do not guess around a missing decision.

A chunk (`chunks[]` in the manifest) is at most ~700 lines split at function boundaries, so one chunk fits in one
session. Port chunks in order; each PR must compile on its own (use the stub rule below).

## 3. Layering and the stub rule

Packages (see `FLUTTER_MIGRATION.md` section A2):

```
sarim_core   pure Dart, NO flutter, NO drift, NO dart:io.  models, entities, engines, insights, util
sarim_data   pure Dart + drift + sqlite3. db, backup, remote (REST), repositories.   depends on sarim_core
sarim_pdf    pure Dart + pdf.                                                        depends on sarim_core
sarim_ui     Flutter. theme, components.                                             depends on sarim_core
apps/sarim   Flutter app. state (Riverpod), navigation, shell, tabs, screens, platform plugins
```

Dependencies only point down this list. `sarim_core` and `sarim_data` must run under plain `dart test` so agents can
verify without an emulator.

**Stub rule.** A WP may reference a symbol owned by a later WP (`forward_refs`) or by a mutually dependent WP
(`co_dependent_with`). Port that symbol's *declaration only* (fields, signatures; bodies `throw UnimplementedError()`)
into the owner's `dart_targets` file, marked `// STUB(WP-xxx)`. The owning WP replaces the stub and must leave
no `STUB(` markers when it is `done`. `grep -rn "STUB(" packages apps` must be empty at gate G9.

`WP-102` (entities) and `WP-103` (utilities) are mutually dependent: do 102 first, stub what 103 owns.

## 4. Kotlin to Dart semantics: traps that silently change results

These are the most likely sources of wrong numbers. Treat each as a hard rule.

| Kotlin | Dart | Rule |
|---|---|---|
| `Double.roundToLong()` / `roundToInt()` / `Math.round` | `double.round()` | **Different on negatives.** Kotlin rounds half up toward +infinity (`-2.5 -> -2`); Dart rounds half away from zero (`-2.5 -> -3`). Implement one `roundHalfUp` in WP-101 following the Kotlin spec (ties toward +infinity) and cover it with edge fixtures (`-2.5`, `-0.5`, `0.5`, `0.49999999999999994`, large magnitudes); a naive `(x + 0.5).floor()` is wrong for the last one. Never call `.round()` on money. |
| `a % b` (sign follows dividend) | `a % b` (always >= 0) | Use `a.remainder(b)` to match Kotlin. |
| `Int / Int` (truncates) | `/` returns double | Use `~/`. |
| `Int` is 32-bit and wraps | `int` is 64-bit | Where Kotlin relies on overflow (hashes, `hashCode`), mask: `x & 0xFFFFFFFF` and sign-fix. Search the Kotlin for `.hashCode()` and bit ops. |
| `Long` | `int` | Fine on native targets (64-bit). Do **not** build for web. |
| `List.sortedBy`, `sortedWith`, `sortedByDescending` (stable) | `List.sort` (**not stable**) | Use `mergeSort` from `package:collection` for every sort. Never `List.sort`. |
| `mutableMapOf`, `mutableSetOf` (insertion ordered) | `{}` / `{}` set (insertion ordered) | Same. But Kotlin `hashMapOf` / `HashSet` order is unspecified: do not depend on it. |
| `Double.toString()` (`1.0E10`) | `toString()` (`10000000000.0`) | Never stringify a double without the shared formatter (`SarimNumberFormat`). |
| `String.format`, `BigDecimal` | none | Already banned in Kotlin `commonMain`; port the custom `HALF_UP` formatter from `SarimNumberFormat` and do not substitute `toStringAsFixed`, which can differ on binary-representation edge cases. |
| `abs(x) < 0.01` epsilons | same | Copy every epsilon literally. Never "tidy" them. |
| `coerceAtLeast`, `coerceIn` | `max`, `clamp` | Equivalent, but keep operand order for NaN behaviour. |
| `null` safety (`?:`, `?.`, `!!`) | same | `!!` becomes `!`; keep the crash behaviour. |
| `data class` `copy()` / `equals` | `freezed` | Value equality must hold; entities are `freezed` classes. |
| `Regex` | `RegExp` | Re-check each pattern: Kotlin `Regex` matches use Java syntax. Port with a test per pattern. |
| `String.lowercase()` / `uppercase()` | `toLowerCase()` / `toUpperCase()` | Locale-insensitive in both; fine. |
| `Instant`/time via `PlatformTime` | own implementation | Port `PlatformTime` (WP-101) first; do **not** substitute `DateTime` for its day-boundary logic. |
| Compose `remember`, `LaunchedEffect` | widget state / Riverpod | UI only; see section 5. |

Coroutines: `suspend fun` becomes `Future`, `Flow`/`StateFlow` becomes `Stream`/Riverpod. Preserve operation order
(Kotlin `withPlatformLock` sections become a Dart mutex via `package:synchronized`).

## 5. UI work packages (P7, P8)

- Import Material widgets from `package:material_ui/material_ui.dart` (plus `package:flutter/widgets.dart`). Never import
  `package:flutter/material.dart` or `cupertino.dart` (deprecated since Flutter 3.47, and their types do not mix with
  `material_ui`). Before adding any UI package, confirm it supports `material_ui`; otherwise ask via `QUESTIONS.md`.
- Port structure and behaviour; use the theme tokens from WP-701, never hard-coded colours or sizes that Kotlin takes
  from `SarimColors`/theme files.
- Every number shown goes through the ported formatter (no Rs prefix, no +/- sign; see commit `4609cda`).
- Parity is judged by golden screenshots from the Kotlin app (see `PARITY.md` section 5), reviewed by a human at gate G8.
- Do not invent screens, copy, or flows. Missing detail means read the Kotlin, not design.

## 6. Verification commands (must all pass before `done`)

```bash
python3 tools/flutter/gen_manifest.py --check          # manifest is current, 100% of files assigned
dart format --output=none --set-exit-if-changed .
dart analyze --fatal-infos .
dart test packages/sarim_core                            # per package you touched
dart test packages/sarim_data
dart run parity/runner.dart --suite <suite> --wp <WP-id> # fixtures for this WP (PARITY.md); exit 0 required
flutter test apps/sarim                                  # P5 onward
grep -rn "STUB(" <your dart_targets>                     # must be empty when you mark done
```

A parity failure means the Dart is wrong. Never edit a fixture to match Dart output. If a fixture itself looks wrong,
regenerate it from Kotlin (WP-001 tooling) and log the discrepancy in `QUESTIONS.md`.

## 7. Commits and PRs

- Message: `flutter(WP-301c2): port SarimLinkEngine partyBalance..entityLedgerTransactions` (WP id, chunk, what).
- PR body: WP id, files ported (lines in / lines out), tests ported (count), parity suites run (pass counts),
  KOTLIN-QUIRKs found, STUBs left (owner WPs).
- Touch only the files your WP lists plus the package barrel (regenerated by `tools/flutter/gen_barrels.py`) and the
  manifest status line. Never reformat unrelated files.

## 8. Roles for multi-agent runs

- **Orchestrator**: runs `status.py`, assigns WPs whose dependencies are `done`, merges PRs, regenerates barrels and the
  manifest, enforces gates (`FLUTTER_MIGRATION.md` section C2). Only the orchestrator edits `pubspec.yaml` files.
- **Worker**: executes exactly one WP or chunk using the loop in section 2.
- **Reviewer**: a separate agent re-derives the parity result independently and diffs Dart against Kotlin for
  semantic traps in section 4. A worker never approves its own PR.
- Parallelism: WPs in the same phase with all dependencies `done` may run in parallel. Chunks of one file are sequential.
  Cycles (`co_dependent_with`) are done by one worker, or sequentially with stubs.

## 9. Worker prompt template

```
You are porting one work package of the Sarim app from Kotlin to Dart.
Rules: docs/flutter/AGENTS.md (read it). Work package: <paste the JSON object for the WP, or WP id + chunk>.
Kotlin source to port: <paths from kotlin_sources / chunk range>. Tests to port: <ports_tests>.
Target files: <dart_targets>. Port behaviour exactly; do not refactor. Apply the semantic-trap table in section 4.
Use the stub rule for symbols owned by other WPs. Run every command in section 6 and paste the pass counts.
If anything is ambiguous, stop and write it to docs/flutter/QUESTIONS.md instead of guessing.
Output: a PR following section 7.
```

## 10. Stop conditions

Stop and report instead of continuing when: the Flutter SDK is missing; a gate in section C2 has not passed for a
dependency; a fixture and the Kotlin tests disagree; a decision listed under "Open questions" is needed; you would have
to change a tolerance, delete an assertion, or edit Kotlin outside WP-001.
