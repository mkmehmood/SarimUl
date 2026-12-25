package com.example.data.remote.notifications

import com.example.platform.SarimHttp
import com.example.platform.SarimLock
import com.example.platform.epochMillis
import com.example.platform.sarimIoDispatcher
import com.example.platform.sarimSynchronized
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Shared Cloudflare Push Worker client for notifying workspace admins when a gated team member
 * submits an item for approval. Used by Android, Desktop, and iOS.
 */
class SarimPushNotifierClient(
  private val clockMs: () -> Long = { epochMillis() },
  private val sleepFn: suspend (Long) -> Unit = { delay(it) },
  private val postFn: suspend (idToken: String, pendingId: String) -> Int = ::defaultPostNotify,
) {
  private val throttleLock = SarimLock()
  @Volatile private var lastNotifyAt: Long = 0L

  suspend fun notifyAdmins(idTokenProvider: suspend () -> String?, pendingId: String) {
    if (pendingId.isBlank()) return
    val shouldProceed = sarimSynchronized(throttleLock) {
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

    suspend fun defaultPostNotify(idToken: String, pendingId: String): Int = withContext(sarimIoDispatcher) {
      val sanitizedId = pendingId.replace("\\", "\\\\").replace("\"", "")
      val resp = SarimHttp.post(
        url = PUSH_WORKER_URL,
        body = """{"pendingId":"$sanitizedId"}""".encodeToByteArray(),
        contentType = "application/json",
        headers = mapOf("authorization" to "Bearer $idToken"),
        connectTimeoutMs = 8_000L,
        readTimeoutMs = 8_000L,
      )
      resp.code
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
