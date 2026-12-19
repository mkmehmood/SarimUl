import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.compose.multiplatform)
  alias(libs.plugins.kotlin.compose)
}

kotlin {
  jvmToolchain(21)
  compilerOptions {
    freeCompilerArgs.addAll(
      "-Xno-param-assertions",
      "-Xno-call-assertions",
      "-Xno-receiver-assertions",
    )
  }
}

dependencies {
  implementation(project(":shared"))
  implementation(compose.desktop.currentOs)
  implementation(libs.kotlinx.coroutines.swing)
  implementation(libs.org.json)
  testImplementation(kotlin("test"))
  testImplementation(libs.junit)
  testImplementation(libs.androidx.sqlite.bundled)
  testImplementation(libs.kotlinx.coroutines.test)
}

sourceSets.test {
  kotlin.srcDir("../shared/src/contractTest/kotlin")
}

// Commit this build was made from; the in-app updater compares it with the latest GitHub release.
val buildInfoDir = layout.buildDirectory.dir("generated/buildinfo")
val generateBuildInfo by tasks.registering {
  // Everything the task needs is captured here so it stays compatible with the configuration cache.
  val sha = providers.environmentVariable("GITHUB_SHA").orElse("dev")
  val outDir = layout.buildDirectory.dir("generated/buildinfo")
  inputs.property("sha", sha)
  outputs.dir(outDir)
  doLast {
    val dir = outDir.get().asFile.apply { mkdirs() }
    dir.resolve("build-info.properties").writeText("gitSha=${sha.get()}\n")
  }
}

tasks.named<org.gradle.language.jvm.tasks.ProcessResources>("processResources") {
  dependsOn(generateBuildInfo)
  from(buildInfoDir)
  duplicatesStrategy = DuplicatesStrategy.INCLUDE
  val gsFile = file("../app/google-services.json")
  if (gsFile.exists()) {
    from(gsFile.parentFile) {
      include("google-services.json")
    }
  }
  val fontDir = file("../shared/src/commonMain/composeResources/font")
  if (fontDir.exists()) {
    from(fontDir) {
      include("*.ttf")
      into("fonts")
    }
  }
  val logoFile = file("../shared/src/commonMain/composeResources/drawable/brand_logo.jpg")
  if (logoFile.exists()) {
    from(logoFile)
  }
}

compose.desktop {
  application {
    mainClass = "com.example.desktop.MainKt"
    buildTypes.release.proguard {
      isEnabled.set(true)
      obfuscate.set(true)
      optimize.set(false)
      configurationFiles.from(project.file("proguard-rules.pro"))
    }
    nativeDistributions {
      targetFormats(TargetFormat.Deb, TargetFormat.Exe, TargetFormat.Msi, TargetFormat.Dmg)
      packageName = "Sarim"
      // jlink would otherwise strip modules (java.sql, java.naming, jdk.unsupported...) that SQLite/JSON/Ktor-style code loads reflectively.
      includeAllModules = true
      packageVersion = "1.0.0"
      // Same artwork as the Android launcher icon, so every app in the release carries the app icon.
      linux { iconFile.set(project.file("icons/icon.png")) }
      macOS { iconFile.set(project.file("icons/icon.icns")) }
      windows {
        iconFile.set(project.file("icons/icon.ico"))
        // Fixed UUID so a newer .exe/.msi upgrades the installed app instead of installing side by side. Never change it.
        upgradeUuid = "f715b8f3-193a-4983-ad10-a7fdefb065e3"
        menuGroup = "Sarim"
        shortcut = true
        dirChooser = true
        perUserInstall = true
      }
    }
  }
}
