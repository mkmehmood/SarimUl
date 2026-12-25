package com.example

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cold start with the fingerprint lock on must show ONE splash (the splash itself waits for the unlock), and sheets /
 * dialogs / pickers (separate windows above the lock screen) must not be drawn while the lock is up.
 */
class SplashLockOnceTest {

  private fun source(path: String): String {
    var dir: File? = File("").absoluteFile
    while (dir != null) {
      val f = File(dir, path)
      if (f.isFile) return f.readText()
      dir = dir.parentFile
    }
    throw AssertionError("Source file not found: $path")
  }

  private val shared = "shared/src/commonMain/kotlin/com/example"

  @Test fun coldStartSplashIsTheLockScreenWhenTheLockIsOn() {
    val activity = source("app/src/main/java/com/example/MainActivity.kt")
    assertTrue(activity.contains("locked = viewModel.coldStartLockActive()"))
    assertTrue(activity.contains("viewModel.dismissSplash(alreadyUnlocked = true)"))
    val desktop = source("desktopApp/src/main/kotlin/com/example/desktop/Main.kt")
    assertTrue(desktop.contains("viewModel.coldStartLockActive()"))
    assertTrue(desktop.contains("dismissSplash(alreadyUnlocked = true)"))
  }

  @Test fun unlockingOnTheSplashDoesNotLockAgain() {
    val vm = source("$shared/viewmodel/SarimViewModel.kt")
    assertTrue(vm.contains("fun dismissSplash(alreadyUnlocked: Boolean = false)"))
    assertTrue(vm.contains("prefs.fingerprintLockEnabled && canEnterWorkspace && !alreadyUnlocked"))
  }

  @Test fun windowsAreNotDrawnWhileTheAppIsLocked() {
    listOf(
      "$shared/ui/components/ledger/AccordionHistory.kt",
      "$shared/ui/components/dialogs/GlassAlertDialog.kt",
      "$shared/ui/components/dialogs/DatePickerOverlay.kt",
      "$shared/ui/components/dialogs/FullScreenPhotoViewer.kt",
      "app/src/main/java/com/example/ui/components/InAppCameraOverlay.kt",
    ).forEach { assertTrue("$it must stop drawing while locked", source(it).contains("if (LocalSarimAppLocked.current) return")) }
    assertTrue(source("app/src/main/java/com/example/MainActivity.kt").contains("LocalSarimAppLocked provides state.isLockedByFingerprint"))
    assertFalse(source("app/src/main/java/com/example/MainActivity.kt").contains("locked = false,\n              onUnlocked = {},"))
  }
}
