package com.example.data.remote

import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Shared Cloudflare Push Worker client for notifying workspace admins when a gated team member
 * submits an item for approval. Used by both Android ([SarimPush]) and Desktop
 * ([com.example.desktop.DesktopFirebaseCloudBackend]).
 */
class SarimPushNotifierClient(
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val sleepFn: suspend (Long) -> Unit = { delay(it) },
  private val postFn: suspend (idToken: String, pendingId: String) -> Int = ::defaultPostNotify,
) {
  private val throttleLock = Any()
  @Volatile private var lastNotifyAt: Long = 0L

  /**
   * Notifies admins via the push Worker at most once per [NOTIFY_GAP_MS] (15 s) and retries on
   * HTTP 403 because a freshly committed pending doc may not yet be visible to the Worker.
   */
  suspend fun notifyAdmins(idTokenProvider: suspend () -> String?, pendingId: String) {
    if (pendingId.isBlank()) return
    val shouldProceed = synchronized(throttleLock) {
      val now = clockMs()
      if (lastNotifyAt != 0L && now - lastNotifyAt < NOTIFY_GAP_MS) {
        false
      } else {
        lastNotifyAt = now
        true
      }
    }
    if (!shouldProceed) return

    for (wait in RETRY_DELAYS_MS) {
      if (wait > 0L) sleepFn(wait)
      val status = try {
        val token = idTokenProvider()?.takeIf { it.isNotBlank() } ?: return
        postFn(token, pendingId)
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        return
      }
      if (status != 403) return
    }
  }

  companion object {
    const val PUSH_WORKER_URL = "https://sarim-push.3mahmoodkhan.workers.dev/notify"
    const val NOTIFY_GAP_MS = 15_000L
    val RETRY_DELAYS_MS = longArrayOf(0L, 3_000L, 8_000L)

    suspend fun defaultPostNotify(idToken: String, pendingId: String): Int = withContext(Dispatchers.IO) {
      val conn = (URI.create(PUSH_WORKER_URL).toURL().openConnection() as HttpURLConnection)
      try {
        conn.requestMethod = "POST"
        conn.connectTimeout = 8_000
        conn.readTimeout = 8_000
        conn.doOutput = true
        conn.setRequestProperty("authorization", "Bearer $idToken")
        conn.setRequestProperty("content-type", "application/json")
        val sanitizedId = pendingId.replace("\\", "\\\\").replace("\"", "")
        conn.outputStream.use { it.write("""{"pendingId":"$sanitizedId"}""".toByteArray(Charsets.UTF_8)) }
        conn.responseCode
      } finally {
        conn.disconnect()
      }
    }
  }
}

object SarimPushNotifier {
  const val PUSH_WORKER_URL = SarimPushNotifierClient.PUSH_WORKER_URL
  const val NOTIFY_GAP_MS = SarimPushNotifierClient.NOTIFY_GAP_MS

  val defaultClient = SarimPushNotifierClient()

  suspend fun notifyAdmins(idTokenProvider: suspend () -> String?, pendingId: String) {
    defaultClient.notifyAdmins(idTokenProvider, pendingId)
  }
}
