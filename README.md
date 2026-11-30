<div align="center">
<img width="1200" height="475" alt="GHBanner" src="https://ai.google.dev/static/site-assets/images/share-ais-513315318.png" />
</div>

# Run and deploy your AI Studio app

This contains everything you need to run your app locally.

View your app in AI Studio: https://ai.studio/apps/52c8b0ba-b077-481f-806a-9a270888770d

## Project structure (Compose Multiplatform)

| Module | What it is |
| --- | --- |
| `shared` | Kotlin Multiplatform library (Android + Desktop). Room schema, DAO, business engines (balances, formulas, stock, metrics), formatting and theme colours. JVM-shared code lives in `shared/src/jvmShared/kotlin`; platform code in `androidMain` / `desktopMain`. |
| `app` | Android app (Firebase, camera, PDF, sharing, workers and all current screens) built on `shared`. |
| `desktopApp` | Compose Desktop app on the same schema (`~/.sarim/naswar_dealers.sqlite`). Run with `gradle :desktopApp:run`. |

Screens, components and the ViewModel move into `shared` in later phases.

## Run Locally

**Prerequisites:**  [Android Studio](https://developer.android.com/studio)


1. Open Android Studio
2. Select **Open** and choose the directory containing this project
3. Allow Android Studio to fix any incompatibilities as it imports the project.
4. Create a file named `.env` in the project directory and set `GEMINI_API_KEY` in that file to your Gemini API key (see `.env.example` for an example)
5. Remove this line from the app's `build.gradle.kts` file: `signingConfig = signingConfigs.getByName("debugConfig")`
6. Run the app on an emulator or physical device
7. If you have already published your app in AI Studio, please [request upload key reset](https://support.google.com/googleplay/android-developer/answer/9842756#zippy=%2Crequest-an-upload-key-reset) in Google Play Console.
