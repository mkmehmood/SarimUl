// ANDROID-ONLY: on-device call diagnostics. Logcat lines from this app are unreliable on some ROMs (the system log
// drops them), so every call event is also written to a small file the person can share from Call Summary Setup.
package com.example.calls

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CallDiagnostics {
  private const val FILE_NAME = "call_diagnostics.log"
  private const val MAX_BYTES = 48_000
  private val lock = Any()
  @Volatile private var file: File? = null

  /** Safe to call from any entry point (receiver, services, activity); only the first call in a process does work. */
  fun attach(context: Context) {
    if (file != null) return
    synchronized(lock) {
      if (file != null) return
      file = File(context.applicationContext.filesDir, FILE_NAME)
    }
    append("process started pid=${android.os.Process.myPid()}")
  }

  /** Never throws and never records phone numbers: callers pass counts and states only. */
  fun append(message: String) {
    val f = file ?: return
    runCatching {
      synchronized(lock) {
        val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        f.appendText("$stamp [${android.os.Process.myPid()}] $message\n")
        if (f.length() > MAX_BYTES) {
          val kept = f.readText().takeLast(MAX_BYTES / 2)
          f.writeText(kept.substringAfter('\n', kept))
        }
      }
    }
  }

  fun read(context: Context): String = runCatching {
    synchronized(lock) {
      val f = file ?: File(context.applicationContext.filesDir, FILE_NAME)
      if (f.exists()) f.readText() else ""
    }
  }.getOrDefault("")
}
