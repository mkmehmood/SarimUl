import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.compose.multiplatform)
  alias(libs.plugins.kotlin.compose)
}

kotlin { jvmToolchain(21) }

dependencies {
  implementation(project(":shared"))
  implementation(compose.desktop.currentOs)
  implementation(libs.kotlinx.coroutines.swing)
  implementation(libs.org.json)
}

tasks.named<org.gradle.language.jvm.tasks.ProcessResources>("processResources") {
  val gsFile = file("../app/google-services.json")
  if (gsFile.exists()) {
    from(gsFile.parentFile) {
      include("google-services.json")
    }
  }
  // One source of truth for brand assets: reuse the Android fonts and logo so both apps look identical.
  from("../app/src/main/res/font") { into("fonts") }
  from("../app/src/main/res/drawable") { include("brand_logo.jpg") }
}

compose.desktop {
  application {
    mainClass = "com.example.desktop.MainKt"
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
