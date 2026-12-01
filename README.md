# Sarim (Compose Multiplatform)

Naswar dealer ledger app: customers, sales, production, payments, factory/store stock, calculator reconciliation, reports and cloud sync. One Kotlin codebase runs on **Android** and **Desktop (JVM)**.

## Project structure

| Module | What it is |
| --- | --- |
| `shared` | Kotlin Multiplatform library (targets: `android` and `desktop`). Holds nearly everything: Room schema/DAO, business engines (balances, formulas, stock, metrics), repositories and sync, `SarimViewModel`, theme, components, tabs, screens, navigation routes and the shared shell. JVM-shared code is in `shared/src/jvmShared/kotlin`; the few platform actuals are in `androidMain` / `desktopMain`. |
| `app` | Thin Android host: `MainActivity`, `AppShell`, `AuthScreen`, `SplashScreen`, `SarimNavigation`, Firebase/FCM, camera, OSM map, PDF/share, workers and the Android implementations of the shared interfaces. |
| `desktopApp` | Compose Desktop host (`com.example.desktop.MainKt`) with its own platform, prefs, photo renderer, OSM map card and a Firestore-backed `CloudBackend`. Data lives in `~/.sarim/naswar_dealers.sqlite`. Run with `gradle :desktopApp:run`; package with `gradle :desktopApp:packageDistributionForCurrentOS` (Deb, Msi, Dmg). |

There is no iOS target yet.

## Migration status

**Done (in `shared`):**
- Material 3 Expressive theme and typography (fonts supplied per platform through `SarimFonts`, system fallback on desktop).
- Components: `GlassAlertDialog`, `AccordionHistory`, `RecordBadges`, `EditHistoryCard`, `DatePickerOverlay`, `SarimComponents`, `SarimCharts`, `SarimRecordTable`, `SkeletonLoaders`, `FailedOpsDialog`, `PasswordResetDialog`, `InvoiceShareHost`, `StatementShareFlow`, `FullScreenPhotoViewer`, `PhotoAttachmentBar` and others.
- Data layer: `SarimRepository`, `SarimSyncAndBackupRepository`, `SarimBackupService`, web-schema mappers, sync planning and the recycle-restore engine.
- `SarimViewModel`, built from `SarimDependencies(dao, prefs: AppPrefs, cloud: CloudBackend, platform: SarimPlatform)`.
- All tabs (`Overview`, `Sales`, `Production`, `Payments`, `Factory`, `Calculator`, `RepSales`) and the screen groups under `ui/screens`, plus `NavigationDrawer`, `SarimSharedShell` and the `SarimRoute` definitions.
- A working desktop app on the same ViewModel and schema.

**Platform seams** (interfaces/hooks that each host implements):

| Concern | Shared hook | Android | Desktop |
| --- | --- | --- | --- |
| Cloud sync | `CloudBackend` / `SyncRemote` | `FirebaseSyncManager` | `DesktopFirebaseCloudBackend` |
| Preferences | `AppPrefs`, `LastSyncStore` | `PreferencesManager` | `DesktopPrefs` |
| Platform services | `SarimPlatform` | `AndroidSarimPlatform` | `DesktopPlatform` |
| Avatar photos | `SarimPhotoRenderer` | `CoilPhotoRenderer` | `DesktopPhotoRenderer` |
| Dialog dim/blur | `SarimWindowEffects` | `installSarimWindowEffects()` | no-op |
| Map, camera, other UI | `SarimPlatformUiHooks` | `AndroidPlatformUiHooks` | `DesktopOsmMapCard` etc. |

**Remaining:**
- Move `AppShell`, `AuthScreen`, `SplashScreen` and the navigation host (`SarimNavigation`) from `app` into `shared` where they have no Android-only calls (Android back handling, intents and push taps stay behind hooks).
- Replace the remaining Android-only pieces behind interfaces: in-app camera, PDF export/sharing, notifications, workers.
- Decide on an iOS target (needs `commonMain`-only code for anything still using `java.*`).
- Add a desktop job to CI (see below).

## CI

| Workflow | When | What |
| --- | --- | --- |
| `Android PR Check` | pull requests and feature branches | compile, debug APK and unit tests |
| `Release Latest Android APK` | push to `main` | tests, signed release + debug APK, updates the `latest` release |

Both restore `google-services.json` and the upload keystore from repository secrets and **fail early if the Firebase client package does not match `applicationId`**. The secret is for `com.gullzubair.sarim`, so do not change `applicationId` in `app/build.gradle.kts` unless you also update the `GOOGLE_SERVICES_JSON` secret (changing it to `com.sarim.dealersapp` broke every `main` build until it was reverted). Gradle compiler and test errors are surfaced as run annotations. There is no desktop job yet; `gradle :shared:desktopTest :desktopApp:jar` is the command to run before pushing shared changes.

## Guidance for AI assistants and contributors

**Put new work in `shared` first.** Anything that is not Android-specific belongs in `shared`, not in `app`.

- **Business rules, data, engines, ViewModel, UI** go in `shared/src/jvmShared/kotlin` (or `commonMain` when they avoid JVM-only APIs such as `java.*`). Both apps use that code.
- **Android-only code** (Firebase, camera, location, PDF/share intents, notifications, workers, `AndroidManifest`) stays in `app` or `shared/src/androidMain`. Desktop-only code goes in `desktopApp` or `shared/src/desktopMain`.
- **Reach platform features through an interface** (see the seam table) and install the implementation from the host, rather than importing Android classes into shared code.
- **Do not add Android imports** (`android.*`, `androidx.activity/core/navigation`, `coil`, `com.example.R`) to `shared/commonMain` or `shared/jvmShared`. Shared helpers that `app` calls must be `public`, not `internal`.
- **Match the web app** (https://github.com/mkmehmood/sarim) for rules, wording and sync shapes. Firestore documents must stay compatible with it.
- **Verify before pushing.** CI and the tests in `app/src/test` and `shared/src/desktopTest` are the compile check. Look at the run after every push and fix failures before moving on.
- Keep the `sarimul` repository aligned with this one (same `main`).
