

## Project structure (Compose Multiplatform)

| Module | What it is |
| --- | --- |
| `shared` | Kotlin Multiplatform library (Android + Desktop). Room schema, DAO, business engines (balances, formulas, stock, metrics), formatting and theme colours. JVM-shared code lives in `shared/src/jvmShared/kotlin`; platform code in `androidMain` / `desktopMain`. |
| `app` | Android app (Firebase, camera, PDF, sharing, workers and all current screens) built on `shared`. |
| `desktopApp` | Compose Desktop app on the same schema (`~/.sarim/naswar_dealers.sqlite`). Run with `gradle :desktopApp:run`. |

**Phase 2 (done):** the Material 3 Expressive theme (`SarimTheme`, typography, shapes) and the platform-free components (`BalanceMath`, `SarimComponents`, `SarimCharts`, `SarimRecordTable`, `SkeletonLoaders`) now live in `shared/src/jvmShared`. Platform hooks: fonts via `SarimFonts.install(...)` (Android: `installSarimFonts()` in `app`), avatar photos via `SarimPhotoRenderer` (Android: `CoilPhotoRenderer`).

**Phase 3 (done):** `GlassAlertDialog`, `AccordionHistory`, `RecordBadges` and `EditHistoryCard` live in `shared/src/jvmShared`. Dialog/sheet dim and blur-behind go through the `SarimWindowEffects` hook (Android: `installSarimWindowEffects()` in `app`; no-op elsewhere). Helpers that `app` calls must be public, not `internal`, once they live in `shared`.

**Phase 4 (done):** the data layer moved into `shared`: `SarimRepository`, `SarimSyncAndBackupRepository`, `SarimBackupService`, `UuidSyncRegistry`, `SarimWebSchema`, `SarimWebPullMappers`, `RemoteActivityPlanner`, `FormulaUnitsReconciler`, `SarimRecycleRestoreEngine`. Cloud access goes through the `SyncRemote` interface (Android: `FirebaseSyncManager`), preferences through `LastSyncStore` (Android: `PreferencesManager`), backup naming through `BackupNames`. Firestore `Timestamp` parsing is installed via `SarimWebSchema.externalEpochReader`. CI now annotates Gradle compiler/test errors.

**Phase 5 (done):** `SarimViewModel` lives in `shared/src/jvmShared` and extends the multiplatform `androidx.lifecycle.ViewModel`. It is built from `SarimDependencies(dao, prefs: AppPrefs, cloud: CloudBackend, platform: SarimPlatform)`. Android supplies them in `SarimViewModelFactory` (`AndroidSarimPlatform`, `FirebaseSyncManager : CloudBackend`, `PreferencesManager : AppPrefs`); `SarimViewModel.syncManager` / `.feedbackManager` extension properties give Android UI the concrete classes. `SarimRoute`/`SarimNavAction`, `UserPrefs`, `StatementKind`, `NotificationTarget`, `PhotoResolver` and `AppLockGuard` moved with it. A desktop `SarimPlatform` + `CloudBackend` (local-only is fine) is the next step for running the real ViewModel on desktop.

**Remaining:** the tabs and screens (all now only need `SarimViewModel`, which is shared; move the ones with no Android imports first), then `AppShell`/navigation host. Android-only pieces to keep behind interfaces: camera, OSM map, PDF/share, Firebase, workers.

## Guidance for AI assistants and contributors

**Put new work in `shared` first.** The app is being migrated to Compose Multiplatform, so anything that is not Android-specific belongs in the `shared` module, not in `app`.

- **Business rules, data and engines** (balances, formulas, units, stock, store rules, link/delete guards, formatting, Room entities and DAO, web-schema mapping) go in `shared/src/jvmShared/kotlin` (or `commonMain` when it has no JVM-only APIs such as `java.*`). The Android app and the desktop app both use that code.
- **Android-only code** (Firebase, camera, location, PDF/share intents, notifications, workers, `AndroidManifest`) stays in `app` or `shared/src/androidMain`. Desktop-only code goes in `desktopApp` or `shared/src/desktopMain`.
- **Screens, components and the ViewModel** still live in `app` for now. When you touch one, keep the logic out of the composable: put the rule in `shared` and call it from the screen, so the screen can move later without a rewrite.
- **Do not add new Android imports** (`android.*`, `androidx.*` other than Compose/Room/lifecycle already used by `shared`) to `shared/commonMain` or `shared/jvmShared`.
- **Match the web app** (https://github.com/mkmehmood/sarim) for rules, wording and sync shapes. Firestore documents must stay compatible with it.
- **Verify before pushing.** The GitHub Actions builds (`Release Latest Android APK`, `Multiplatform (desktop + iOS)`) and the unit tests in `app/src/test` and `shared/src/desktopTest` are the compile check. Check the run after every push and fix failures before moving on.
- Keep the `sarimul` repository aligned with this one (same `main`).


