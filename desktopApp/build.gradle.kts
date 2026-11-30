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
}

compose.desktop {
  application {
    mainClass = "com.example.desktop.MainKt"
    nativeDistributions {
      targetFormats(TargetFormat.Deb, TargetFormat.Msi, TargetFormat.Dmg)
      packageName = "Sarim"
      packageVersion = "1.0.0"
    }
  }
}
