import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/*
 * Compose Multiplatform shared module (Android + Desktop).
 *
 * Code that runs on every JVM target lives in `src/jvmShared/kotlin` and is compiled into both the
 * Android and the Desktop target (it may use JDK APIs such as java.util / java.time / javax.crypto,
 * and org.json, which Android provides and desktop gets from org.json:json).
 * Platform-specific code goes to `src/androidMain/kotlin` and `src/desktopMain/kotlin`.
 */
plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.android.kotlin.multiplatform.library)
  alias(libs.plugins.compose.multiplatform)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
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

  android {
    namespace = "com.example.shared"
    compileSdk { version = release(37) }
    minSdk = 24
    compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
  }

  jvm("desktop")

  sourceSets {
    val jvmSharedDir = "src/jvmShared/kotlin"

    commonMain.dependencies {
      api(libs.cmp.runtime)
      api(libs.cmp.foundation)
      api(libs.cmp.ui)
      api(libs.cmp.material3)
      api(libs.cmp.material.icons.extended)
      api(libs.androidx.room.runtime)
      api(libs.kotlinx.coroutines.core)
      api(libs.androidx.lifecycle.viewmodel)
    }
    androidMain {
      kotlin.srcDir(jvmSharedDir)
      dependencies {
        implementation(libs.kotlinx.coroutines.android)
      }
    }
    val desktopMain by getting {
      kotlin.srcDir(jvmSharedDir)
      dependencies {
        implementation(libs.androidx.sqlite.bundled)
        implementation(libs.kotlinx.coroutines.swing)
        implementation(libs.org.json)
      }
    }
    val desktopTest by getting {
      dependencies {
        implementation(libs.junit)
      }
    }
  }
}

dependencies {
  add("kspAndroid", libs.androidx.room.compiler)
  add("kspDesktop", libs.androidx.room.compiler)
}
