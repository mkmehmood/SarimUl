# SarimUl iOS Wrapper (`iosApp/`)

This directory holds the SwiftUI wrapper for the Compose Multiplatform `:shared` module (`iosArm64` + `iosSimulatorArm64`).

> **Note:** This repository was migrated on a Linux CI/build host without macOS/Xcode, so `.xcodeproj` generation and iOS framework linking must be run on a macOS runner with Xcode 16+.

## Build on macOS

The Xcode project is generated from `project.yml` with [XcodeGen](https://github.com/yonaskolb/XcodeGen); it is not committed.

```sh
brew install xcodegen
cd iosApp && xcodegen generate && open Sarim.xcodeproj
```

A pre-build script runs `./gradlew :shared:embedAndSignAppleFrameworkForXcode -Psarim.enableIos=true`, which builds the `SarimShared` framework and the Compose resources. Needs macOS, Xcode 16+ and JDK 21.

Firebase: set `SARIM_FIREBASE_API_KEY` and `SARIM_FIREBASE_PROJECT_ID` as build settings (CI fills them from the `GOOGLE_SERVICES_JSON` secret), or drop a `GoogleService-Info.plist` into `iosApp/iosApp/` (git-ignored). `ContentView.swift` reads either.

CI: the `ios` job in `android-ci.yml` builds the app for the Simulator on every push/PR, and the `ios-package` job in `release.yml` produces `GullZubair-Sarim-ios-unsigned.ipa` (and a signed `GullZubair-Sarim-ios.ipa` when the signing secrets are set).

## Deliberately Android-Only Features (Not Ported)
- Call summary popup (`CallOverlay`, `CallOverlayService`, `CallSummaryActivity`, `CallerScreeningService`, `IncomingCallReceiver`)
- FCM background push service & WorkManager periodic sync workers
- In-app camera overlay
- APK/MSI self-updater (`AppUpdateCard` and `AppUpdateAutoCheck` are no-ops on iOS)
