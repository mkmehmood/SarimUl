# Sarim (Compose Multiplatform)

Naswar dealer ledger app: customers, sales, production, payments, factory/store stock, calculator reconciliation, reports and cloud sync. One Kotlin codebase runs on **Android** and **Desktop (JVM)**.

## Project structure

| Module | What it is |
| --- | --- |
| `shared` | Kotlin Multiplatform library (targets: `android`, `desktop`, `iosArm64`, `iosSimulatorArm64`). Holds nearly everything: Room schema/DAO, business engines (balances, formulas, stock, metrics), repositories and sync, `SarimViewModel`, theme, components, tabs, screens, navigation routes/host (`SarimNavHost`), shared shell (`AppShell`, `AuthScreen`, `SplashScreen`), notification/action classifiers, and photo caption helpers. All shared code lives in `shared/src/commonMain/kotlin` (enforced by `:shared:checkCommonMainImports`); thin OS actuals live in `jvmCommonMain`, `androidMain`, `desktopMain`, and `iosMain`. |
| `app` | Thin Android host: `MainActivity` (intents, runtime permissions, push taps), Firebase/FCM, CameraX overlay, OSM map, PDF/share exporters, WorkManager (`PendingSyncWorker`), and the Android implementations of the shared interfaces/hooks. |
| `desktopApp` | Compose Desktop host (`com.example.desktop.MainKt`) reusing shared `AuthScreen`, `AppShell`, and `SarimNavHost` with its own `DesktopPlatform`, `DesktopPrefs`, Skiko photo renderer, OSM map card, captioned production photo exporter, and Firestore REST `CloudBackend`. Data lives in `~/.sarim/naswar_dealers.sqlite`. Run with `gradle :desktopApp:run`; package with `gradle :desktopApp:packageDistributionForCurrentOS` (Deb, Msi, Dmg). |

## Migration status

**Done (in `shared`):**
- Material 3 Expressive theme and typography (fonts supplied per platform through `SarimFonts`, system fallback on desktop).
- Shell & Navigation: `AppShell` (adaptive `ModalNavigationDrawer` + wide-screen `NavigationRail`), `AuthScreen`, `SplashScreen` (with solar/lunar dial & lock overlay), `NavigationDrawer`, `SarimSharedShell`, `SarimRoute`, and pure Compose Multiplatform `SarimNavController` / `SarimNavHost`.
- Components: `GlassAlertDialog`, `AccordionHistory`, `RecordBadges`, `EditHistoryCard`, `DatePickerOverlay`, `SarimComponents`, `SarimCharts`, `SarimRecordTable`, `SkeletonLoaders`, `FailedOpsDialog`, `PasswordResetDialog`, `InvoiceShareHost`, `StatementShareFlow`, `FullScreenPhotoViewer`, `PhotoAttachmentBar` and others.
- Data layer & Pure Logic: `SarimRepository`, `SarimSyncAndBackupRepository`, `SarimBackupService`, Firestore-schema mappers, sync planning, recycle-restore engine, `SarimNotificationTargets`, `SarimActionClassifier`, and `SarimProductionCaptions`.
- `SarimViewModel`, built from `SarimDependencies(dao, prefs: AppPrefs, cloud: CloudBackend, platform: SarimPlatform)`.
- All tabs (`Overview`, `Sales`, `Production`, `Payments`, `Factory`, `Calculator`, `RepSales`) and all screen groups under `ui/screens`.
- Working Desktop app sharing the same ViewModel, schema, `AuthScreen`, `AppShell`, and navigation host, with its own dedicated CI job.

**Platform seams** (interfaces/hooks that each host implements):

| Concern | Shared hook | Android | Desktop |
| --- | --- | --- | --- |
| Cloud sync | `CloudBackend` / `SyncRemote` | `FirebaseSyncManager` | `DesktopFirebaseCloudBackend` |
| Preferences | `AppPrefs`, `LastSyncStore` | `PreferencesManager` | `DesktopPrefs` |
| Platform & Workers | `SarimPlatform` (`enqueueBackgroundSync`, `onForegroundChanged`, `sendReport`, `sendStatement`, `shareDayInvoice`, `notifyStatus`, `notifyFailure`) | `AndroidSarimPlatform` + `PendingSyncWorker` + `PdfExporter`/`OwnActionNotifier` | `DesktopPlatform` (HTML/text exports in `~/.sarim/exports`) |
| Camera / Photo picker | `SarimPhotoAttachments` | `AndroidPhotoAttachmentBar` + `InAppCameraOverlay` | `DesktopPhotoAttachmentBar` |
| Production photo share | `SarimProductionPhotoShare` | `ProductionPhotoSharer` | Captioned JPEG export in `DesktopUiHooks` |
| Avatar photos | `SarimPhotoRenderer` | `CoilPhotoRenderer` | `SkikoPhotoRenderer` |
| Dialog dim/blur | `SarimWindowEffects` | `installSarimWindowEffects()` | no-op |
| Back, unlock, auth, logo, maps, pickers | `SarimPlatformUiHooks` | `AndroidPlatformUiHooks` | `DesktopUiHooks` + `DesktopOsmMapCard` |

**iOS Target Status:**
- **Migrated (`iosArm64` + `iosSimulatorArm64`, framework `SarimShared`).** All shared code lives in `shared/src/commonMain` with zero JVM-only imports, paired with `shared/src/iosMain` actuals (`PlatformClock`, `PlatformLock`, `PlatformCrypto`, `PlatformTime`, `PlatformHttp`/`PlatformFileOps`, `IosDatabase`, `MainViewController`) and the SwiftUI wrapper under `iosApp/`. Compiling/linking the iOS framework and Xcode app requires a macOS runner with Xcode 16+ (configured in `.github/workflows/android-ci.yml` and `release.yml`).

## Android vs Desktop parity (audited against `main`, Dec 2026)

**Verdict: not identical.** All screens, navigation, theme, view model, database, sync *logic* and statement/report text live in `shared` and behave the same on both. The differences below are platform glue or known gaps. Update this table whenever either side changes.

### Shared (one implementation)
UI, tabs, navigation, theme (WCAG AA tested), `SarimViewModel`, Room schema/DAO, repositories, `StatementTextBuilder`, `StatementPdfLayoutBuilder` & `InvoiceDrawLayoutBuilder` (shared platform-neutral draw-command lists for statements, reports, and day invoices), `ApprovalGrouping`, `RecycleBinScope`, `RemoteActivity*`, fonts and brand logo (single copy in `app/src/main/res`).

### Different implementation, same behaviour
| Feature | Android | Desktop |
| --- | --- | --- |
| App lock | Biometric prompt | Account-password prompt (`rememberSplashUnlockController`) |
| Cloud backend & auth | `FirebaseSyncManager` (Firebase SDK + `AndroidFirebaseGateway`) | `DesktopFirebaseCloudBackend` (Firebase Auth/Firestore REST; shared `CloudBackendContractSuite` verified) |
| Notifications | FCM push + local | Tray pop-ups while the app runs |
| Buyer-insight alerts | `BuyerInsightsWorker` every 3 h (no network needed) + high-importance "AI Insights & Audit" channel (`BuyerInsightNotifier`) | Tray pop-ups while the app runs |
| Background sync | WorkManager, 15 min, app closed | Timer, 2 min while the app runs; closing the window hides it to the system tray so sync, alerts and buyer insights keep running (tray menu: Quit). iOS: ~30 s extra time when leaving the app plus a `BGAppRefreshTask` wake-up (iOS decides when, about every 15+ min) that syncs, pulls and runs buyer insights headlessly |
| Realtime updates | Firestore snapshot listeners | 4-second polling |
| Photos | In-app camera (CameraX) or gallery | File picker (up to 6), same 1280 px JPEG compression |
| PDF & invoice export | `StatementPdf` / `StatementShare` (executes shared `PdfDocumentLayout` on `PdfDocument` / `Canvas`) | `DesktopPdfWriter` / `DesktopPlatform` (executes same shared `PdfDocumentLayout` via `Graphics2D`; `PdfLayoutParityContractSuite` verified) |
| Share | Share sheet / WhatsApp intent | Saved to `~/.sarim/exports`, `wa.me` link |
| Back / reset link | System back, intent link | `Esc`, paste-reset-link hook |
| Open backup | "Open with" intent | Command-line argument |
| Caller summary (saved number calls or is called) | `IncomingCallReceiver` + `CallOverlay`: full ledger summary card as a system overlay at the top of the screen, above every app, for incoming and outgoing calls (needs Phone, Call log, Outgoing calls and Display-over-apps permissions; notification fallback otherwise) | Not available (no telephony) |
| Location & route pins | Device GPS/Network (`LocationHelper`) + `Geocoder` + shared `SarimOsmMapCard` route pins | IP geolocation + OSM Nominatim reverse geocoding (`DesktopLocationProvider`) with clear `Approximate (IP)` UI badge + shared `SarimOsmMapCard` route pins (`DesktopLocationAndRoutePinsTest` verified) |

### Known gaps (not equal today)
1. **Google sign-in:** Android only; desktop is email and password.
2. **Server push when the app is closed:** Android only (desktop `registerPushToken` is a no-op).
3. **Haptics:** Android only (no hardware on desktop).
4. **Precision of desktop location:** Desktop resolves approximate ISP/city-level coordinates via IP geolocation + Nominatim (explicitly labeled `Approximate (IP)` in UI and never auto-confirming customer street GPS clusters).
5. **Verified by contract & parity suites:** `FirebaseSyncManager` and `DesktopFirebaseCloudBackend` both pass `shared/src/contractTest/kotlin/com/example/contract/CloudBackendContractSuite.kt`. Statement, report, and day invoice layouts use shared `StatementPdfLayoutBuilder` and `InvoiceDrawLayoutBuilder`, and both `AndroidPdfLayoutParityTest` and `DesktopPdfLayoutParityTest` pass `PdfLayoutParityContractSuite` with identical page counts and extracted text content. Desktop IP location, Nominatim reverse geocoding, approximate labels, and route pins are verified in `DesktopLocationAndRoutePinsTest`.
6. **Not verified:** pixel-level UI screenshot parity across light/dark themes and window/keyboard behaviour (screenshot suite pending).

### Rules to keep parity
- Put new work in `shared` first; add a hook in `SarimPlatformUiHooks` or `SarimPlatform` only for true OS differences, and implement it on **both** platforms in the same PR.
- Any change to `CloudBackend` behaviour must be mirrored in both backends and covered by `CloudBackendContractSuite`.
- Any change to PDF/statement/report/invoice layout must happen in `StatementPdfLayoutBuilder` / `InvoiceDrawLayoutBuilder` (`shared`) and stay verified by `PdfLayoutParityContractSuite`.
- CI must pass `:app` unit tests and `:shared:desktopTest :desktopApp:compileKotlin :desktopApp:test` before merging.

## On-device buyer insights (local AI)

Admin accounts get a "Buyer insights" card on Overview and device alerts for buyer behaviour. It is learned only from this
device's own ledger and never leaves it (`shared/.../data/ai`: `BuyerInsightEngine`, `BuyerInsightsRunner`; plain Kotlin, no
ML library, identical on Android and Desktop).

- **What it learns per customer:** reorder rhythm, order size, rate per kg, how long credit takes to settle, how often they pay.
  Recent behaviour is weighted more, so profiles follow changing habits. The ledger stays the source of truth, so edits and deletes correct it.
- **Insights:** overdue to buy, gone quiet, paying late, credit building up, smaller or bigger orders, lower or higher rate, order expected soon, plus a "next orders expected" forecast.
- **It scores itself:** every run compares the reorder gap it predicted last time with what actually happened and keeps the error per customer
  (`CustomerLearned.errEwmaDays`). Customers it predicts badly get wider thresholds, so alerts get quieter and more accurate over time.
  The learned state is one local `kv_store` row (`ai.buyerModel.v1`, row type `config`, never synced).
- **Importance:** every insight is ranked by severity, the customer's 90-day revenue share, signal strength and confidence.
  HIGH ones are individual heads-up notifications on their own `IMPORTANCE_HIGH` channel; MEDIUM ones are one digest; LOW stay in the app.
  Each is announced once, again only if it gets worse or after a cooldown (3 days HIGH, 7 days MEDIUM). Nothing is posted 22:00 to 07:00.
  The "Alerts on/off" switch on the card controls notifications; the model keeps learning either way.
- **Tap target:** notifications open the customer through the `customer:<id>` notification target.

### Whole-app insights and data audit

The same local pass also covers the rest of the app (`BusinessInsightEngine`, `DataAuditEngine`, shared `AlertPlanner`); results are merged into the Overview **Checks** panel, under the existing
Profit check and Data check: a "Business insights" list, then "More data checks" with the problems the ledger checks above do not already list
(findings they cover are not shown twice, but still count toward the score and alerts). Findings with a safe repair get a one-tap button:
stale customer balances run the existing balance rebuild, collection-link problems run the existing link repair. collection-link problems run the existing link repair, and settled credit sales missing a payment date get the date of the Calculator settlement that paid them (sales with no dated settlement are left alone, since the real day is unknown). Everything else stays manual. Stale balances are judged on the owed balance only. A "sold more than available" finding names the sales involved and says when the same store has unsold stock a day or two away, which usually means a supply date one day off.

- **Business insights** compare this week with the last eight weeks (needs about a month of history): sales down or up, collections slowing,
  credit share rising, a rep selling less, production below cost or margin falling, factory cost per kg rising per formula, operating
  expenses spiking, and no sales entered on a day that is normally busy.
- **Data audit** checks every record type for numbers that do not add up: duplicate customers, stale customer totals (reusing the same
  live-balance rules as the ledger), orphan sales and payments, sale totals, overpaid credit, collections allocating more than collected,
  future dates, duplicate saves, broken payment transfers, supplier link gaps, factory cost and output, production weights, negative raw
  material, stores that sold more than they produced, daily ledger rows and a stuck sync queue. It gives a 0 to 100 health score; each
  distinct problem costs points by severity, not by record count.
- **Notifications:** business trends notify at MEDIUM and up (HIGH individually, MEDIUM in a digest). Audit findings notify only for errors,
  at most once a week each; warnings stay in the card. Everything shares the buyer alerts' channel, quiet hours and on/off switch, and the
  notification memory is shared in the same state row without the planners erasing each other's marks.

## CI

| Workflow | When | What |
| --- | --- | --- |
| `CI (Android, iOS, Desktop)` (`verify`) | pull requests, `main`, `kmp-*` branches | compile, debug APK and Android unit tests |
| `CI (Android, iOS, Desktop)` (`desktop`) | same | `:shared:desktopTest`, `:desktopApp:compileKotlin`, `:desktopApp:jar` (Linux) |
| `CI (Android, iOS, Desktop)` (`desktop-os`) | same | compiles and packages the desktop app on Windows (`.msi`) and macOS (`.dmg`); a macOS runner outage does not fail the check |
| `CI (Android, iOS, Desktop)` (`ios`) | same | compiles the Kotlin/Native framework, generates the Xcode project with XcodeGen and builds the full iOS app for the Simulator |
| `Release Latest (Android, iOS, Windows, macOS, Linux)` | push to `main` | one run builds every platform from the same commit and publishes the rolling `latest` release (jobs below) |

### The `latest` release: one file per device

| Device | File in the `latest` release | Built by job |
| --- | --- | --- |
| Android phone / tablet | `GullZubair-Sarim-release.apk` (+ `GullZubair-Sarim-debug.apk`, `SHA256SUMS.txt`) | `release-android` |
| iPhone / iPad | `GullZubair-Sarim-ios-unsigned.ipa`, and `GullZubair-Sarim-ios.ipa` when iOS signing secrets exist (+ `SHA256SUMS-ios.txt`) | `ios-package` |
| Windows | `Sarim-Desktop-windows.exe`, `Sarim-Desktop-windows.msi`, `Sarim-Desktop-windows-portable.zip` | `desktop-packages` (windows) |
| macOS (Apple Silicon) | `Sarim-Desktop-macos.dmg` | `desktop-packages` (macos) |
| Linux | `Sarim-Desktop-linux.deb` (+ `SHA256SUMS-desktop.txt` for all desktop files) | `desktop-packages` (linux) |

`attach-platforms` uploads the iOS and desktop files to the same release after the Android job. A failed platform never blocks the others; its file is just missing until the next run. **Do not rename these files:** the in-app updaters (`AndroidUpdatePlatform`, `DesktopUpdatePlatform`) look for these exact names, and the stale-asset cleanup in `release.yml` deletes anything not on its allowlist. Mobile files use the `GullZubair-Sarim-*` family and desktop files the `Sarim-Desktop-*` family.

**iOS builds** use `iosApp/project.yml` (XcodeGen) so no `.xcodeproj` is committed. The Firebase API key and project id are read from the same `GOOGLE_SERVICES_JSON` secret as Android. The unsigned `.ipa` has to be re-signed or sideloaded (AltStore, Sideloadly). To get an installable signed `.ipa` add the secrets `IOS_CERT_P12_BASE64`, `IOS_CERT_PASSWORD`, `IOS_PROVISIONING_PROFILE_BASE64` and optionally `IOS_TEAM_ID` and `IOS_EXPORT_METHOD` (`ad-hoc` by default, or `development`, `enterprise`, `app-store`). iOS has no in-app updater.

The desktop packaging jobs bundle `app/google-services.json` (restored from the same secrets) so the desktop cloud backend works; they warn and build without it if no secret is set. Windows installers are signed only if the optional secrets `WINDOWS_CERT_PFX_BASE64` and `WINDOWS_CERT_PASSWORD` are set; otherwise they are unsigned and SmartScreen warns (More info, Run anyway). The macOS `.dmg` is unsigned (needs an Apple Developer ID to fix): right-click, Open the first time. Windows installers are per-user and keep a fixed `upgradeUuid` in `desktopApp/build.gradle.kts` so updates replace the old install; do not change it. Runtimes are large because `includeAllModules = true` is set; trim it with `gradle :desktopApp:suggestRuntimeModules` once the smoke test is trusted. The Android workflows restore `google-services.json` and the upload keystore from repository secrets and **fail early if the Firebase client package does not match `applicationId`**. The secret is for `com.gullzubair.sarim`, so do not change `applicationId` in `app/build.gradle.kts` unless you also update the `GOOGLE_SERVICES_JSON` secret (changing it to `com.sarim.dealersapp` broke every `main` build until it was reverted). Gradle compiler and test errors are surfaced as run annotations.

## Guidance for AI assistants and contributors

**Put new work in `shared` first.** Anything that is not Android-specific belongs in `shared`, not in `app`.

- **Business rules, data, engines, ViewModel, UI** go in `shared/src/commonMain/kotlin` (no `java.*`, `javax.*`, `org.json.*`, `android.*`, or `String.format`). All targets (Android, Desktop, iOS) use that code.
- **Android-only code** (Firebase, camera, location, PDF/share intents, notifications, workers, `AndroidManifest`) stays in `app` or `shared/src/androidMain`. Desktop-only code goes in `desktopApp` or `shared/src/desktopMain`. iOS-only glue goes in `shared/src/iosMain` or `iosApp/`.
- **Reach platform features through an interface** (see the seam table) and install the implementation from the host, rather than importing OS classes into shared code.
- **Do not add JVM/Android imports** (`java.*`, `javax.*`, `org.json.*`, `android.*`, `androidx.activity/core/navigation`, `coil`, `com.example.R`) to `shared/src/commonMain`. Shared helpers that `app` calls must be `public`, not `internal`.
- **Keep Firestore documents and backup files compatible** with what is already stored: do not rename fields, collections or change sync shapes without a migration.
- **Verify before pushing.** Run both `gradle :app:testDebugUnitTest` and `gradle :shared:desktopTest :desktopApp:compileKotlin :desktopApp:jar` before pushing changes.


## Private repository, signing and weak-network updates

**Secrets** (GitHub -> Settings -> Secrets and variables -> Actions):

| Secret | Purpose |
| --- | --- |
| `UPDATE_READ_TOKEN` | Fine-grained token, this repo only, **Contents: Read-only**. Baked into the app so its updater can read this private repo's `latest` release. Not needed if releases are public. It is readable from the APK, so never use a token that can write. |
| `RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD` | Release signing key. Generate with `scripts/generate-signing-secrets.sh`. |
| `GOOGLE_SERVICES_JSON` (or `_BASE64`) | Firebase config, as before. |

Phones only accept an update signed with the same key as the installed app. If the installed apps were signed with `debug.keystore`, keep `DEBUG_KEYSTORE_BASE64` and leave the `RELEASE_*` secrets unset until you are ready for everyone to reinstall once.

**Updater behaviour on a weak connection** (`AppUpdater`): the download resumes from the bytes already saved (HTTP Range, tied to the exact release so parts are never mixed), retries by itself with a 1-2-4-8-16-20 s pause, and shows "Connection lost, trying again". The GitHub checks use ETags so repeat checks cost almost no data or rate limit. A verified installer stays cached until the new version is running, and is offered again when offline. Before installing, the APK is opened with the package manager (right app, not older), and after the user allows "install unknown apps" the install continues by itself.

## Icons (Solar, fully outlined)

Every in-app icon is the [Solar Icon Set](https://www.figma.com/community/file/1166831539721848736) by 480 Design
(CC BY 4.0, credited in Settings) in its *linear* style: pure outlines, no filled shapes, no soft second tone, at
Solar's native 1.5 stroke on a 24-unit grid. They are generated into `shared/.../ui/components/SolarIcons.kt`.
`SolarIcons.Menu` is the sidebar hamburger: three round-capped lines, large / small / medium.

Use them like Material icons: `Icon(SolarIcons.Search, contentDescription = null, tint = ...)`. They are plain
`ImageVector`s tinted by `tint`, so they follow the theme and dark mode. Selected and unselected states use the same
outline; the highlight comes from the colour and the pill behind it.

To change or add an icon, edit `scripts/solar_icon_map.py` (name table, direction-sensitive icons that mirror in
right-to-left layouts, `STROKE_SCALE` for a heavier line) and regenerate:

    npm pack @iconify-json/solar && tar xzf iconify-json-solar-*.tgz
    python3 scripts/port_solar_icons.py package/icons.json

The launcher icon (`mipmap-*`, `brand_logo`) is the business logo and is not part of this set.
