import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/*
 * Compose Multiplatform shared module (Android + Desktop JVM + iOS).
 *
 * ALL shared business logic, data layer, engines, PDF layout, and Compose UI live in
 * `src/commonMain/kotlin` with ZERO `java.*`, `javax.*`, `org.json.*`, `android.*`, or `String.format`.
 * Thin OS primitives live in `src/jvmCommonMain/kotlin` (Android + Desktop), `src/androidMain`,
 * `src/desktopMain`, and `src/iosMain`.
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
      "-Xexpect-actual-classes",
    )
  }

  android {
    namespace = "com.example.shared"
    compileSdk { version = release(37) }
    minSdk = 30
    compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
    // Required for Compose Multiplatform resources with the com.android.kotlin.multiplatform.library
    // plugin: without it composeResources/** (brand_logo.jpg, fonts) is not packaged into the APK and
    // the app crashes at launch with "Missing resource with path: composeResources/.../brand_logo.jpg".
    androidResources { enable = true }
  }

  jvm("desktop")

  // iOS targets are enabled when building on macOS or when -Psarim.enableIos=true is passed.
  val enableIos = providers.gradleProperty("sarim.enableIos").orNull?.toBoolean()
    ?: System.getProperty("os.name").lowercase().contains("mac")
  if (enableIos) {
    listOf(
      iosArm64(),
      iosSimulatorArm64(),
    ).forEach { target ->
      target.binaries.framework {
        baseName = "SarimShared"
        isStatic = true
      }
    }
  }

  sourceSets {
    commonMain.dependencies {
      api(libs.cmp.runtime)
      api(libs.cmp.foundation)
      api(libs.cmp.ui)
      api(libs.cmp.material3)
      // api(libs.cmp.material.icons.extended) // Unused: app uses SolarIcons exclusively; keeping it adds tens of MB to debug APK.
      api(libs.cmp.resources)
      api(libs.androidx.room.runtime)
      api(libs.kotlinx.coroutines.core)
      api(libs.kotlinx.serialization.json)
      api(libs.kotlinx.datetime)
      api(libs.ktor.client.core)
      api(libs.androidx.lifecycle.viewmodel)
    }
    commonTest.dependencies {
      implementation(kotlin("test"))
    }

    val jvmCommonMain by creating {
      dependsOn(commonMain.get())
      dependencies {
        implementation(libs.ktor.client.okhttp)
      }
    }
    androidMain {
      dependsOn(jvmCommonMain)
      dependencies {
        implementation(libs.kotlinx.coroutines.android)
      }
    }
    val desktopMain by getting {
      dependsOn(jvmCommonMain)
      dependencies {
        implementation(libs.androidx.sqlite.bundled)
        implementation(libs.kotlinx.coroutines.swing)
        implementation(libs.org.json)
      }
    }
    val desktopTest by getting {
      dependsOn(commonTest.get())
      dependencies {
        implementation(libs.junit)
      }
    }

    if (enableIos) {
      val iosMain by creating {
        dependsOn(commonMain.get())
        dependencies {
          implementation(libs.androidx.sqlite.bundled)
          implementation(libs.ktor.client.darwin)
        }
      }
      val iosArm64Main by getting { dependsOn(iosMain) }
      val iosSimulatorArm64Main by getting { dependsOn(iosMain) }
      val iosTest by creating {
        dependsOn(commonTest.get())
      }
      val iosArm64Test by getting { dependsOn(iosTest) }
      val iosSimulatorArm64Test by getting { dependsOn(iosTest) }
    }
  }
}

compose.resources {
  publicResClass = true
  packageOfResClass = "com.example.shared.resources"
}

dependencies {
  add("kspAndroid", libs.androidx.room.compiler)
  add("kspDesktop", libs.androidx.room.compiler)
  val enableIos = providers.gradleProperty("sarim.enableIos").orNull?.toBoolean()
    ?: System.getProperty("os.name").lowercase().contains("mac")
  if (enableIos) {
    add("kspIosArm64", libs.androidx.room.compiler)
    add("kspIosSimulatorArm64", libs.androidx.room.compiler)
  }
}

// Guard: fail immediately if any JVM/Android-only import or String.format slips back into commonMain.
val checkCommonMainImports by tasks.registering {
  val srcDir = file("src/commonMain/kotlin")
  val baseDir = projectDir
  inputs.dir(srcDir)
  doLast {
    val forbidden = Regex(
      """^\s*import\s+(java\.|javax\.|org\.json\.|android\.)|\bString\.format\s*\(|"\s*\.format\(|\)\.format\(|""" +
        """\.toSortedMap\(|\.toSortedSet\(|\bsortedMapOf\(|\bsortedSetOf\(|\.javaClass\b|::class\.java\b|""" +
        """@Synchronized\b|\bsynchronized\s*\(|@Jvm(Static|Field|Name|Overloads)\b|\bConcurrentHashMap\b|\bTreeMap\b|""" +
        """\.(putIfAbsent|computeIfAbsent|computeIfPresent|merge)\s*\(|\blocalizedMessage\b""",
    )
    val violations = mutableListOf<String>()
    srcDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
      f.readLines().forEachIndexed { idx, line ->
        val trimmed = line.trimStart()
        if (!trimmed.startsWith("//") && !trimmed.startsWith("*") && !trimmed.startsWith("/*") && forbidden.containsMatchIn(line)) {
          violations += "${f.relativeTo(baseDir)}:${idx + 1}: $trimmed"
        }
      }
    }
    if (violations.isNotEmpty()) {
      throw GradleException(
        "Forbidden JVM/Android APIs found in shared/src/commonMain:\n" + violations.joinToString("\n"),
      )
    }
  }
}

tasks.matching { it.name.startsWith("compile") && it.name.contains("Kotlin") }.configureEach {
  dependsOn(checkCommonMainImports)
}

// Full failure details (message + stack) in CI logs and annotations, so a red test explains itself.
tasks.withType<Test>().configureEach {
  testLogging {
    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    showStackTraces = true
    showCauses = true
  }
}
