package com.example.data.remote.sync

import com.example.platform.epochMillis

import com.example.data.local.AppAccountEntity
import com.example.data.local.ApprovalRequestEntity
import com.example.data.local.DeletionTombstoneEntity
import com.example.data.local.NdappOutboxEntity

/** Minimal view of the signed-in user needed by the sync layer (no Firebase types). */
interface SyncUser {
  val uid: String
  val displayName: String?
  val email: String?
}

data class PendingSubmitItem(
  val collection: String,
  val docId: String,
  val action: String, // "set" | "delete"
  val data: Map<String, Any?>?,
  val isEdit: Boolean = false,
)

data class LiveConfigDocCloudState(
  val exists: Boolean,
  val presentFields: Set<String> = emptySet(),
  val fieldPreviews: Map<String, String> = emptyMap(),
)

data class LiveFirestoreDiagnostics(
  val collectionCounts: Map<String, Int>,
  val configDocs: Map<String, LiveConfigDocCloudState>,
  val fetchedAt: Long = epochMillis(),
)

/** Remote (cloud) operations the repositories depend on. Android implements this with Firestore. */
interface SyncRemote {
  fun currentSyncUser(): SyncUser?
  suspend fun resolveWorkspaceRootUid(): String
  suspend fun pushCollectionBatch(collectionName: String, docs: List<Pair<String, Map<String, Any?>>>): Result<Int>
  suspend fun pushSingletonDoc(collectionName: String, docId: String, data: Map<String, Any?>): Result<Unit>
  suspend fun fetchSingletonDoc(collectionName: String, docId: String): Result<Map<String, Any>?>
  suspend fun fetchWorkspaceRootMeta(): Result<Map<String, Any>?> = Result.success(null)
  suspend fun fetchCollectionDocs(collectionName: String): Result<List<Pair<String, Map<String, Any>>>>
  /**
   * Incremental delta query returning documents whose numeric [updatedField] is >= [sinceEpochMs].
   * Implementations may return `Result.failure(...)` on query/index errors; callers fall back to
   * [fetchCollectionDocs]. Default falls back directly so legacy remotes/fakes stay compatible.
   */
  suspend fun fetchCollectionDocsSince(
    collectionName: String,
    sinceEpochMs: Long,
    updatedField: String = "updatedAt",
  ): Result<List<Pair<String, Map<String, Any>>>> = fetchCollectionDocs(collectionName)
  suspend fun fetchSingleCloudDoc(collection: String, docId: String): Result<Map<String, Any>?>
  suspend fun commitCollectionChanges(collection: String, deleteIds: List<String>, writes: List<Map<String, Any?>>): Result<Int>
  suspend fun pushDeletionTombstones(tombstones: List<DeletionTombstoneEntity>): Result<Int>
  suspend fun purgeDeletionTombstones(): Result<Int>
  suspend fun emitSyncUpdate(collections: Collection<String>)
  suspend fun submitPendingBatch(items: List<PendingSubmitItem>, whoUid: String, whoName: String, whoEmail: String): Result<Int>
  suspend fun loadWorkspaceAccounts(wsUid: String): Result<List<AppAccountEntity>>
  suspend fun fetchOwnPendingDocs(selfUid: String): Result<List<Pair<String, Map<String, Any>>>>
  suspend fun drainOutboxOp(
    op: NdappOutboxEntity,
    isGated: Boolean = false,
    whoUid: String = "",
    whoName: String = "",
    whoEmail: String = "",
    isEdit: Boolean = false,
  ): Result<Unit>
  suspend fun discardApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String): Result<Int>
  suspend fun commitApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String): Result<Int>
  suspend fun deleteOwnPendingDoc(pendingId: String)
}
