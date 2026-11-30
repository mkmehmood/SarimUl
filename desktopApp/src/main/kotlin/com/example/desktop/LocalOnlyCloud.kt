package com.example.desktop

import com.example.data.local.AppAccountEntity
import com.example.data.local.ApprovalRequestEntity
import com.example.data.local.DeletionTombstoneEntity
import com.example.data.local.NdappOutboxEntity
import com.example.data.remote.AdminAccountPrepareResult
import com.example.data.remote.AdminPasswordUpdateResult
import com.example.data.remote.CloudBackend
import com.example.data.remote.LiveFirestoreDiagnostics
import com.example.data.remote.PendingSubmitItem
import com.example.data.remote.RealtimeSyncCallbacks
import com.example.data.remote.SessionCheckResult
import com.example.data.remote.SyncUser

/** Desktop is local-only for now: nothing is sent to or read from the cloud. */
class LocalOnlyCloud : CloudBackend {
  private fun <T> unavailable(): Result<T> =
    Result.failure(UnsupportedOperationException("Cloud sync is not available on desktop yet"))

  override var onQuotaEvent: ((reads: Int, writes: Int) -> Unit)? = null
  override fun clearCachedWorkspace() {}
  override fun stopRealtimeListeners() {}
  override fun startRealtimeListeners(
    selfUid: String, wsUid: String, selfEmail: String, isAdmin: Boolean, isGated: Boolean, callbacks: RealtimeSyncCallbacks,
  ) {}

  override suspend fun checkUserApprovedAndLoadSession(user: SyncUser, isOnline: Boolean): SessionCheckResult =
    SessionCheckResult.OfflineFallback
  override suspend fun verifyCurrentUserPassword(password: String): Result<Unit> = unavailable()
  override suspend fun sendPasswordReset(email: String): Result<Unit> = unavailable()
  override suspend fun verifyPasswordResetCode(code: String): Result<String> = unavailable()
  override suspend fun confirmPasswordReset(code: String, newPassword: String): Result<Unit> = unavailable()
  override suspend fun registerPushToken(): Result<Unit> = Result.success(Unit)
  override suspend fun removePushToken() {}
  override suspend fun prepareAdminAccount(
    email: String, password: String, name: String, roles: List<String>, wsUid: String,
  ): Result<AdminAccountPrepareResult> = unavailable()
  override suspend fun finalizeAdminAccount(
    uid: String, email: String, name: String, roles: List<String>, wsUid: String,
  ): Result<AppAccountEntity> = unavailable()
  override suspend fun fetchLiveDatabaseDiagnostics(wsUid: String): Result<LiveFirestoreDiagnostics> = unavailable()
  override suspend fun adminUpdateRegisteredAccountPassword(
    context: Any, credentialManager: Any, targetAcct: AppAccountEntity, currentPassword: String, newPassword: String,
  ): AdminPasswordUpdateResult = AdminPasswordUpdateResult.Failure("Not available on desktop")
  override suspend fun adminUpdateAccountRoles(targetAcct: AppAccountEntity, nextRoles: List<String>, wsUid: String): Result<Unit> = unavailable()
  override suspend fun adminToggleAccountApproval(targetAcct: AppAccountEntity, newApproved: Boolean, wsUid: String): Result<Unit> = unavailable()
  override suspend fun adminRemoveAccount(targetAcct: AppAccountEntity, wsUid: String): Result<Unit> = unavailable()

  override fun currentSyncUser(): SyncUser? = null
  override suspend fun resolveWorkspaceRootUid(): String = ""
  override suspend fun pushCollectionBatch(collectionName: String, docs: List<Pair<String, Map<String, Any?>>>): Result<Int> = unavailable()
  override suspend fun pushSingletonDoc(collectionName: String, docId: String, data: Map<String, Any?>): Result<Unit> = unavailable()
  override suspend fun fetchSingletonDoc(collectionName: String, docId: String): Result<Map<String, Any>?> = Result.success(null)
  override suspend fun fetchCollectionDocs(collectionName: String): Result<List<Pair<String, Map<String, Any>>>> = Result.success(emptyList())
  override suspend fun fetchSingleCloudDoc(collection: String, docId: String): Result<Map<String, Any>?> = Result.success(null)
  override suspend fun commitCollectionChanges(collection: String, deleteIds: List<String>, writes: List<Map<String, Any?>>): Result<Int> = unavailable()
  override suspend fun pushDeletionTombstones(tombstones: List<DeletionTombstoneEntity>): Result<Int> = unavailable()
  override suspend fun purgeDeletionTombstones(): Result<Int> = Result.success(0)
  override suspend fun emitSyncUpdate(collections: Collection<String>) {}
  override suspend fun submitPendingBatch(items: List<PendingSubmitItem>, whoUid: String, whoName: String, whoEmail: String): Result<Int> = unavailable()
  override suspend fun loadWorkspaceAccounts(wsUid: String): Result<List<AppAccountEntity>> = Result.success(emptyList())
  override suspend fun fetchOwnPendingDocs(selfUid: String): Result<List<Pair<String, Map<String, Any>>>> = Result.success(emptyList())
  override suspend fun drainOutboxOp(
    op: NdappOutboxEntity, isGated: Boolean, whoUid: String, whoName: String, whoEmail: String, isEdit: Boolean,
  ): Result<Unit> = unavailable()
  override suspend fun discardApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String): Result<Int> = unavailable()
  override suspend fun commitApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String): Result<Int> = unavailable()
  override suspend fun deleteOwnPendingDoc(pendingId: String) {}
}
