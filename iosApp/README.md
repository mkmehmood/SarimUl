# SarimUl iOS Wrapper (`iosApp/`)

This directory holds the SwiftUI wrapper for the Compose Multiplatform `:shared` module (`iosArm64` + `iosSimulatorArm64`).

> **Note:** This repository was migrated on a Linux CI/build host without macOS/Xcode, so `.xcodeproj` generation and iOS framework linking must be run on a macOS runner with Xcode 16+.

## Setup on macOS

1. Open Xcode and create a new **iOS App** project inside `iosApp/` using SwiftUI (keep `iosApp/iOSApp.swift`, `iosApp/ContentView.swift`, and `iosApp/IosBridges.swift`).
2. Add a Run Script build phase before **Compile Sources** to build the Kotlin framework:
   ```sh
   cd "$SRCROOT/.."
   ./gradlew :shared:embedAndSignAppleFrameworkForXcode -Psarim.enableIos=true
   ```
   (On macOS, `iosArm64` and `iosSimulatorArm64` are enabled automatically by `shared/build.gradle.kts`.)
3. Add Firebase via Swift Package Manager (`https://github.com/firebase/firebase-ios-sdk`: `FirebaseAuth`, `FirebaseFirestore`) and implement the shared `CloudBackend` protocol in Swift.
4. Keep `GoogleService-Info.plist` **out of git** (add it to `.gitignore` and inject it via CI secrets for release builds).
5. Wire `IosDatabase.shared.getInstance()` (using `BundledSQLiteDriver`) and pass the constructed `SarimViewModel` into `MainViewControllerKt.MainViewController(viewModel:onLogout:)`.
   (The Xcode framework module name configured in `shared/build.gradle.kts` is `SarimShared`.)

## Deliberately Android-Only Features (Not Ported)
- Call summary popup (`CallOverlay`, `CallOverlayService`, `CallSummaryActivity`, `CallerScreeningService`, `IncomingCallReceiver`)
- FCM background push service & WorkManager periodic sync workers
- In-app camera overlay
- APK/MSI self-updater (`AppUpdateCard` and `AppUpdateAutoCheck` are no-ops on iOS)
