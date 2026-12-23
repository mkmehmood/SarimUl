import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

android {
  namespace = "com.example"
  compileSdk { version = release(37) }

  defaultConfig {
    applicationId = "com.gullzubair.sarim"
    minSdk = 30
    targetSdk = 36
    // CI numbers every release build so each one installs over the previous one.
    versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
    versionName = "1.0"
    // Commit this build was made from; the in-app updater compares it with the latest GitHub release.
    buildConfigField("String", "GIT_SHA", "\"${System.getenv("GITHUB_SHA") ?: "dev"}\"")
    // Store embedded updater token and optional release signer pin SHA-256 XOR-masked rather than plaintext literals.
    val rawUpdateToken = System.getenv("UPDATE_READ_TOKEN").orEmpty()
    val rawCertPins = System.getenv("RELEASE_CERT_SHA256").orEmpty()
    fun xorMaskPair(plain: String, seed: Long): Pair<String, String> {
      if (plain.isEmpty()) return "new int[0]" to "new int[0]"
      val bytes = plain.toByteArray(Charsets.UTF_8)
      val masked = IntArray(bytes.size)
      val key = IntArray(bytes.size)
      var state = seed xor -0x61c8864680b583ebL
      for (i in bytes.indices) {
        state = state * 6364136223846793005L + 1442695040888963407L
        val k = ((state ushr 24) and 0xFF).toInt() xor ((i * 37 + 0x5A) and 0xFF)
        key[i] = k
        masked[i] = (bytes[i].toInt() and 0xFF) xor k
      }
      return "new int[]{${masked.joinToString(",")}}" to "new int[]{${key.joinToString(",")}}"
    }
    val buildSeed = (System.getenv("GITHUB_SHA") ?: "sarim-local-build").hashCode().toLong()
    val (tokenMasked, tokenKey) = xorMaskPair(rawUpdateToken, buildSeed xor 0x51A7E291L)
    val (pinsMasked, pinsKey) = xorMaskPair(rawCertPins, buildSeed xor 0x29F4C107L)
    val (appIdMasked, appIdKey) = xorMaskPair(applicationId ?: "", buildSeed xor 0x73D90A13L)
    // Google Sign-In web client ID. The google-services plugin normally generates R.string.default_web_client_id,
    // but it does nothing (the build only warns) when google-services.json is missing or has no web OAuth client,
    // and sign-in then fails with "default_web_client_id not found". Resolve the ID here as a fallback:
    // GOOGLE_WEB_CLIENT_ID env var, else the web client (type 3) in app/google-services.json for this applicationId,
    // else the one registered for this app's Firebase project (a public identifier, not a secret).
    val webClientId: String = System.getenv("GOOGLE_WEB_CLIENT_ID")?.trim()?.takeIf { it.isNotEmpty() }
      ?: runCatching {
        val gs = file("google-services.json")
        if (!gs.exists()) null else {
          val root = groovy.json.JsonSlurper().parse(gs) as Map<*, *>
          (root["client"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
            .filter { c -> (((c["client_info"] as? Map<*, *>)?.get("android_client_info") as? Map<*, *>)?.get("package_name")) == applicationId }
            .flatMap { c -> (c["oauth_client"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>() }
            .firstOrNull { o -> (o["client_type"] as? Number)?.toInt() == 3 }
            ?.get("client_id") as? String
        }
      }.getOrNull()
      ?: "124313576124-408rl178jlpua4qgcb25lb85hbautsda.apps.googleusercontent.com"
    buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$webClientId\"")
    buildConfigField("int[]", "UPDATE_TOKEN_MASKED", tokenMasked)
    buildConfigField("int[]", "UPDATE_TOKEN_KEY", tokenKey)
    buildConfigField("int[]", "CERT_PINS_MASKED", pinsMasked)
    buildConfigField("int[]", "CERT_PINS_KEY", pinsKey)
    buildConfigField("int[]", "EXPECTED_APP_ID_MASKED", appIdMasked)
    buildConfigField("int[]", "EXPECTED_APP_ID_KEY", appIdKey)

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  kotlin {
    compilerOptions {
      freeCompilerArgs.addAll(
        "-Xno-param-assertions",
        "-Xno-call-assertions",
        "-Xno-receiver-assertions",
      )
    }
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  sourceSets {
    getByName("test") {
      kotlin.srcDir("../shared/src/contractTest/kotlin")
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the Secrets Gradle Plugin convention.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  // Compose Multiplatform shared core (data layer, engines, theme colours) — also used by :desktopApp.
  implementation(project(":shared"))
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // Installs the precompiled (baseline) profiles that ship inside Compose and other AndroidX libraries. This app is
  // sideloaded from GitHub releases, not Play, so nothing else would install them: faster first open and smoother scrolling.
  implementation(libs.androidx.profileinstaller)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.core)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.view)
  // implementation(libs.androidx.compose.material.icons.core) // Unused: app uses SolarIcons exclusively.
  // implementation(libs.androidx.compose.material.icons.extended) // Unused: adds tens of MB to unshrunk debug APK.
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  // implementation(libs.androidx.navigation.compose) // Unused: custom type-safe navigation state in shared module.
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.coil.compose)
  implementation(libs.androidx.work.runtime.ktx)
  // implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  implementation(libs.firebase.firestore)
  implementation(libs.firebase.auth)
  implementation(libs.firebase.messaging)
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services)
  implementation(libs.googleid)
  // implementation(libs.firebase.appcheck.recaptcha)
  // implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  // implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  // "ksp"(libs.moshi.kotlin.codegen)
}

tasks.withType<Test>().configureEach {
  // Robolectric downloads its Android jar at test time; Maven Central answers 429 on busy CI runners, so use the
  // Google-hosted Central mirror (the jars are also cached in the workflows).
  systemProperty("robolectric.dependency.repo.id", "central-mirror")
  systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
  testLogging {
    events("failed")
    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    showStackTraces = true
  }
}
