pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("androidx.*")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

plugins {
  id("com.gradle.develocity") version "4.0.2"
}

develocity {
  buildScan {
    termsOfUseUrl.set("https://gradle.com/help/legal-terms-of-use")
    termsOfUseAgree.set("yes")
    // Publish a Build Scan only from GitHub Actions and only when the build fails
    // (scans.gradle.com links are public to anyone who has the URL).
    publishing.onlyIf { System.getenv("CI") != null && it.buildResult.failures.isNotEmpty() }
    uploadInBackground.set(false)
  }
}

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
  }
}

rootProject.name = "Gull and Zubair"

include(":shared")
include(":app")
include(":desktopApp")
