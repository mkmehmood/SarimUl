# KMP Migration Summary (`SarimUl`)

All shared business logic, data models, Room entities/DAOs, repositories, ViewModels, and Compose UI have been migrated from the `shared/src/jvmShared` `srcDir` hack into true Kotlin Multiplatform `shared/src/commonMain`.

## 1. Module & Source-Set Architecture

- `:shared`
  - `commonMain` — All shared application code (formerly `jvmShared`), pure Kotlin/Compose Multiplatform with zero `java.*`, `javax.*`, `android.*`, `org.json.*`, `BigDecimal`, or `String.format` imports (enforced by `:shared:checkCommonMainImports`).
  - `jvmCommonMain` — Shared JVM actuals used by both Android and Desktop (`PlatformClockJvm`, `PlatformLockJvm`, `PlatformCryptoJvm`, `PlatformTimeJvm`, `PlatformNetJvm`, `JvmFileSecurity`, `AppUpdater`, `AppUpdateUi`).
  - `androidMain` — Android target bridge feeding `:app`.
  - `desktopMain` — Compose Desktop JVM target bridge feeding `:desktopApp` (Windows MSI/EXE, Linux, macOS).
  - `iosMain` (`iosArm64`, `iosSimulatorArm64`) — Kotlin/Native actuals and Swift bridge registries (`PlatformClockIos`, `PlatformLockIos`, `PlatformCryptoIos`, `PlatformTimeIos`, `PlatformNetIos`, `AppUpdateHooksIos`, `SharedPlatformIos`, `MainViewController`).
  - `commonTest` — Cross-platform golden & contract tests (`SarimNumberFormatGoldenTest`, `SarimJsonTest`, `SarimUrlCodecTest`, `SarimBackupCryptoContractTest`).
- `:app` — Thin Android shell (retains Android-only features).
- `:desktopApp` — Compose Desktop JVM shell (Windows MSI/EXE packaging via `jpackage`).
- `iosApp/` — Minimal SwiftUI wrapper hosting `MainViewController` and native bridges (`IosBridges.swift`: CryptoKit, CommonCrypto PBKDF2-HMAC-SHA512, Security `SecRandomCopyBytes`, `URLSession`).

## 2. Key `commonMain` Platform Seams

Located under `shared/src/commonMain/kotlin/com/example/platform/` (plus `ui/components/AppUpdateHooks.kt`):

- `PlatformClock.kt` — `currentEpochMillis()`, monotonic timestamps.
- `PlatformLock.kt` — `PlatformLock` / `withPlatformLock` replacing JVM `synchronized`.
- `PlatformCrypto.kt` — `SHA-256`, `PBKDF2-HMAC-SHA512`, `AES-256-GCM`, and CSPRNG backing byte-compatible `.gznd` v4 encrypted backups without introducing external native dependencies.
- `PlatformTime.kt` — Calendar/date formatting, parsing, and timezone offsets replacing `java.util.Calendar`, `java.text.SimpleDateFormat`, and `java.time.*`.
- `PlatformNet.kt` — HTTP requests, URI validation/parsing, IO error checks, and file ops replacing `java.net.HttpURLConnection`, `java.net.URI`, and `java.io.*`.
- `SarimNumberFormat.kt` — Pure Kotlin decimal/money/percentage formatting and `HALF_UP` plain-decimal formatting replacing `String.format` and `java.math.BigDecimal`.
- `SarimUrlCodec.kt` — Pure UTF-8 percent-encoding/decoding replacing `URLEncoder`/`URLDecoder`.
- `SarimJson.kt` — Pure Kotlin JSON object/array parser and serializer replacing `org.json.*`.
- `AppUpdateHooks.kt` — `expect fun AppUpdateCard()` and `expect fun AppUpdateAutoCheck(authenticated: Boolean, viewModel: SarimViewModel)` (real updater on `jvmCommonMain`; no-op on `iosMain`).

## 3. Preserved Invariants & Android-Only Exclusions

- **Preserved**:
  - Room database version `11` and existing migrations unchanged.
  - Firestore collections, fields, and sync schema unchanged.
  - `.gznd` v4 encrypted backup wire format byte-compatible (`legacy_v4_fixture.gznd`).
  - Money/rounding/ledger math and renderer-agnostic PDF layouts (`DocumentDrawCommands`, `StatementPdfLayout`, `InvoiceDrawLayoutBuilder`) preserved.
- **Android-only (not ported)**:
  - Call summary overlay (`CallOverlay`, `CallOverlayService`, `CallSummaryActivity`, `CallerScreeningService`, `IncomingCallReceiver`)
  - FCM push notification service
  - WorkManager background workers
  - In-app camera overlay
  - APK self-update installer
- **Pre-existing warnings flagged (not modified)**:
  - `SarimDatabaseProvider.kt` registers `MIGRATION_3_4` through `MIGRATION_8_9` and `MIGRATION_10_11` — **`MIGRATION_9_10` is missing** (with `.fallbackToDestructiveMigration(true)` enabled). Review and add a real schema migration if upgrading devices from v9 to v10.
  - `shared/build.gradle.kts` emits a non-fatal Kotlin Default Hierarchy Template warning due to explicit `dependsOn()` edges linking `androidMain` and `desktopMain` to `jvmCommonMain`.
  - Pre-existing `DesktopLocationAndRoutePinsTest` failures (unrelated to KMP migration): `approximateDesktopVisitsCreateRoutePinsWithoutOverwritingCustomerGpsCluster` inserts 3 visits with `updatedAt >= now` whereas `SarimLinkEngine.evaluateAutoLocationCluster` requires 3 *past* visits older than 2 seconds; `desktopRoutePinsMapAndApproximateLabelRenderInComposeScene` hits a headless Skiko `sksl_shared` SIGABRT on this Linux container. All other Desktop cloud/codec/security/PDF tests pass.

## 4. Verification Fixes Applied

- **iOS (`shared/src/iosMain` & `iosApp/`)**:
  - Fixed `MainViewController.kt` to host the real shared `AppShell` (replacing a broken `SarimSharedShell` reference).
  - Updated `iOSApp.swift`, `ContentView.swift`, and `IosBridges.swift` to `import SarimShared` (matching `baseName = "SarimShared"` in `shared/build.gradle.kts`).
  - Added `@ConstructedBy(SarimDatabaseConstructor::class)` + `expect object SarimDatabaseConstructor : RoomDatabaseConstructor<SarimDatabase>` in `SarimDatabase.kt` and added `shared/src/iosMain/kotlin/com/example/data/local/IosDatabase.kt` (`BundledSQLiteDriver`) for Room KMP on iOS.
  - Added missing `kotlinx.cinterop` (`useContents`, `ExperimentalForeignApi`) and explicit `NSLocale(localeIdentifier = "en_US_POSIX")` in `PlatformTimeIos.kt`.
  - Replaced `PlatformFileOps` stubs in `PlatformNetIos.kt` with real `isFile`, `length`, parent directory creation on `writeText`, binary-safe `sha256FileHex`, and standardized path containment checks.
  - Replaced non-CSPRNG fallback in `PlatformClockIos.kt` with Apple OS `arc4random_buf`.
  - Hardened `IosBridges.swift` (AES-GCM tag/length checks, `followRedirects == false` delegate, `SecRandomCopyBytes` status check, password buffer zeroing).
- **Android 11 (API 30) minimum & Cross-Platform Parity** (minimum raised from API 24; the shared parser below is kept because the JVM code is also used by Desktop):
  - Replaced `java.time.Instant.parse` (API 26+) in `PlatformTimeJvm.kt` with an API-24-safe ISO-8601 instant parser and added `PlatformTimeIsoTest` in `commonTest`.
  - Embedded the 155-byte `legacy_v4_fixture.gznd` fixture inside `SarimBackupCryptoContractTest` (`commonTest`) so legacy decryption parity is verified on Android, Desktop, and iOS.
- **Docs & Tooling**:
  - Updated `tools/cycle-audit/run.sh` to include `commonMain/platform` + `jvmCommonMain/platform` and removed obsolete `org.json` / `AppUpdater.kt` workarounds.
  - Updated `README.md` and `iosApp/README.md` to remove stale `jvmShared` references and reflect `SarimShared` / `IosDatabase`.

## 5. Verification & Platform Build Limits

- **CI (`.github/workflows/android-ci.yml`)**:
  - `verify` (`ubuntu-latest`): Android Kotlin compile, debug APK assemble, unit tests.
  - `desktop` (`ubuntu-latest`): `:shared:checkCommonMainImports`, `:shared:desktopTest` (runs `commonTest` + `desktopTest`), `:desktopApp:compileKotlin`, `:desktopApp:jar`.
  - `ios` (`macos-latest`, triggered on `workflow_dispatch` or `kmp-*` branches): `:shared:compileKotlinIosSimulatorArm64`, `:shared:linkDebugFrameworkIosSimulatorArm64`.
  - `windows` (`windows-latest`, triggered on `workflow_dispatch`): `:desktopApp:packageMsi` installer artifact.
- **Local container limits (Linux-only)**:
  - iOS Kotlin/Native compilation, Xcode linking (`iosApp/`), and Simulator tests cannot run on Linux; verify via the `ios` macOS GitHub Actions job or a macOS machine with Xcode.
  - Windows MSI packaging (`:desktopApp:packageMsi`) requires Windows; verify via the `windows` GitHub Actions job or a Windows machine.
  - Android Emulator/ADB is unavailable in this environment; verify UI runtime smoke tests on device/emulator.
