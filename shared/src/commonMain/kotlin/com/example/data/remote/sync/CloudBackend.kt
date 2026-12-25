package com.example.data.remote.sync

import com.example.data.local.AppAccountEntity
import com.example.data.local.ApprovalRequestEntity
import com.example.data.model.AccountSessionInfo

sealed interface AdminAccountPrepareResult {
  data class Ready(val uid: String, val email: String, val name: String, val roles: List<String>) : AdminAccountPrepareResult
  data class NeedsAdoptConfirm(val uid: String, val email: String, val name: String, val roles: List<String>) : AdminAccountPrepareResult
  data class Blocked(val title: String, val message: String) : AdminAccountPrepareResult
}

sealed interface AdminPasswordUpdateResult {
  data object Updated : AdminPasswordUpdateResult
  data class NeedsResetEmail(val message: String) : AdminPasswordUpdateResult
  data class Failure(val message: String) : AdminPasswordUpdateResult
}

sealed interface SessionCheckResult {
  data class Allowed(val session: AccountSessionInfo) : SessionCheckResult
  data class Denied(val reason: String) : SessionCheckResult
  data object OfflineFallback : SessionCheckResult
}

interface RealtimeSyncCallbacks {
  fun getSessionStartMillis(): Long
  fun isCurrentlyOnline(): Boolean
  fun onForceSignOut(reason: String)
  fun onSessionDocChanged(info: AccountSessionInfo)
  fun onRemotePing(collections: List<String>)
  fun onAdminPendingSnapshot(items: List<ApprovalRequestEntity>)
  fun onOwnPendingResolved(item: ApprovalRequestEntity)
  fun onSettingsConfigDoc(doc: Map<String, Any>)
  fun onTeamDoc(doc: Map<String, Any>)
  fun onYearCloseSignal(doc: Map<String, Any>)
  fun onStoresDoc(doc: Map<String, Any>)
  fun onFormulasDoc(doc: Map<String, Any>)
  fun onDailyLedgerDoc(doc: Map<String, Any>)
  fun onCategoryDoc(colKey: String, doc: Map<String, Any>)
  fun onDeletionsSnapshot(upserts: List<Pair<String, Map<String, Any>>>, removedIds: List<String>)
  fun onPhotosSnapshot(upserts: List<Pair<String, Map<String, Any>>>)
  fun onRecordCollectionSnapshot(
    collection: String,
    docs: List<Pair<String, Map<String, Any>>>,
    removedIds: List<String>,
  )
}

/** Full cloud/auth surface used by the ViewModel. Android implements it with Firebase. */
interface CloudBackend : SyncRemote {
  var onQuotaEvent: ((reads: Int, writes: Int) -> Unit)?
  fun clearCachedWorkspace()
  fun stopRealtimeListeners()
  fun startRealtimeListeners(
    selfUid: String,
    wsUid: String,
    selfEmail: String,
    isAdmin: Boolean,
    isGated: Boolean,
    callbacks: RealtimeSyncCallbacks,
  )
  suspend fun checkUserApprovedAndLoadSession(user: SyncUser, isOnline: Boolean): SessionCheckResult
  suspend fun signInWithCredentials(email: String, password: String): Result<SyncUser> =
    Result.failure(UnsupportedOperationException("Email/password sign-in is unavailable"))
  suspend fun verifyCurrentUserPassword(password: String): Result<Unit>
  suspend fun sendPasswordReset(email: String): Result<Unit>
  suspend fun verifyPasswordResetCode(code: String): Result<String>
  suspend fun confirmPasswordReset(code: String, newPassword: String): Result<Unit>
  suspend fun registerPushToken(): Result<Unit>
  suspend fun removePushToken()
  suspend fun prepareAdminAccount(email: String, password: String, name: String, roles: List<String>, wsUid: String): Result<AdminAccountPrepareResult>
  suspend fun finalizeAdminAccount(uid: String, email: String, name: String, roles: List<String>, wsUid: String): Result<AppAccountEntity>
  suspend fun fetchLiveDatabaseDiagnostics(wsUid: String): Result<LiveFirestoreDiagnostics>
  /** [context] and [credentialManager] are platform handles (Android Context / CredentialManager). */
  suspend fun adminUpdateRegisteredAccountPassword(
    context: Any,
    credentialManager: Any,
    targetAcct: AppAccountEntity,
    currentPassword: String,
    newPassword: String,
  ): AdminPasswordUpdateResult
  suspend fun adminUpdateAccountRoles(targetAcct: AppAccountEntity, nextRoles: List<String>, wsUid: String): Result<Unit>
  suspend fun adminToggleAccountApproval(targetAcct: AppAccountEntity, newApproved: Boolean, wsUid: String): Result<Unit>
  suspend fun adminRemoveAccount(targetAcct: AppAccountEntity, wsUid: String): Result<Unit>
}
