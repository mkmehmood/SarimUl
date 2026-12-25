package com.example

import com.example.data.local.AppAccountEntity
import com.example.data.local.ApprovalRequestEntity
import com.example.data.local.DeletionTombstoneEntity
import com.example.data.local.prefs.LastSyncStore
import com.example.data.local.NdappOutboxEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.local.SarimDao
import com.example.data.remote.sync.PendingSubmitItem
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.data.remote.sync.SyncRemote
import com.example.data.remote.sync.SyncUser
import com.example.data.remote.sync.UuidSyncRegistry
import com.example.data.repository.SarimSyncAndBackupRepository
import com.example.platform.epochMillis
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DeltaSyncEngineTest {

  private fun newRepo(
    dao: SarimDao = InMemorySarimDao(),
    remote: RecordingDeltaRemote = RecordingDeltaRemote(),
  ): Pair<SarimSyncAndBackupRepository, RecordingDeltaRemote> {
    val prefs = object : LastSyncStore {
      override suspend fun setLastSync(millis: Long) {}
    }
    return SarimSyncAndBackupRepository(dao = dao, syncManager = remote, prefs = prefs) to remote
  }

  private fun saleMap(id: String, customer: String, total: Double, updatedAt: Long): Map<String, Any> = linkedMapOf(
    "id" to id,
    "customerName" to customer,
    "mode" to "SALE",
    "paymentType" to "CREDIT",
    "quantityKg" to 10.0,
    "pricePerKg" to (total / 10.0),
    "totalValue" to total,
    "date" to "2026-03-01",
    "timestamp" to updatedAt,
    "createdAt" to updatedAt,
    "updatedAt" to updatedAt,
  )

  private fun customerMap(id: String, name: String, updatedAt: Long): Map<String, Any> = linkedMapOf(
    "id" to id,
    "name" to name,
    "phone" to "03001234567",
    "createdAt" to updatedAt,
    "updatedAt" to updatedAt,
  )

  @Test
  fun initialSyncDoesFullReconcileAndSetsCursors(): Unit = runBlocking {
    val dao = InMemorySarimDao()
    val (repo, remote) = newRepo(dao)
    val t1 = epochMillis() - 600_000L
    remote.collections[SarimFirestoreSchema.COL_SALES] = listOf("s1" to saleMap("s1", "Ali", 5000.0, t1))
    remote.workspaceMeta = mapOf("lastWrite" to mapOf("ts" to t1, "collections" to listOf(SarimFirestoreSchema.COL_SALES)))

    val res = repo.syncWithFirestore(isGated = false)
    assertTrue(res.isSuccess)
    assertTrue(remote.fullFetchCalls.contains(SarimFirestoreSchema.COL_SALES))
    assertTrue(remote.fullFetchCalls.contains(SarimFirestoreSchema.COL_DELETIONS))
    assertTrue(remote.deltaFetchCalls.isEmpty())
    assertTrue(repo.uuidRegistry.getLastFullReconcileAt() > 0L)
    assertTrue(repo.uuidRegistry.getCollectionCursor(SarimFirestoreSchema.COL_SALES) >= t1)
    assertNotNull(dao.getAllSales().firstOrNull { it.id == "s1" })
  }

  @Test
  fun unchangedWorkspaceLastWriteSkipsAllCollectionAndSingletonReads(): Unit = runBlocking {
    val dao = InMemorySarimDao()
    val (repo, remote) = newRepo(dao)
    val t1 = epochMillis() - 600_000L
    remote.collections[SarimFirestoreSchema.COL_SALES] = listOf("s1" to saleMap("s1", "Ali", 5000.0, t1))
    remote.workspaceMeta = mapOf("lastWrite" to mapOf("ts" to t1, "collections" to listOf(SarimFirestoreSchema.COL_SALES)))

    assertTrue(repo.syncWithFirestore(isGated = false).isSuccess)
    repo.uuidRegistry.setLastSeenWorkspaceWriteTs(t1)
    remote.clearCalls()

    assertTrue(repo.syncWithFirestore(isGated = false).isSuccess)
    assertEquals(1, remote.metaFetchCount)
    assertTrue(remote.fullFetchCalls.isEmpty())
    assertTrue(remote.deltaFetchCalls.isEmpty())
    assertTrue(remote.singletonFetchCalls.isEmpty())
  }

  @Test
  fun changedLastWriteFetchesOnlyTouchedCollectionViaDeltaWithSkewOverlap(): Unit = runBlocking {
    val dao = InMemorySarimDao()
    val (repo, remote) = newRepo(dao)
    val t1 = epochMillis() - 600_000L
    val t2 = t1 + 300_000L
    remote.collections[SarimFirestoreSchema.COL_SALES] = listOf("s1" to saleMap("s1", "Ali", 5000.0, t1))
    remote.collections[SarimFirestoreSchema.COL_CUSTOMERS] = listOf("c1" to customerMap("c1", "Zain", t1))
    remote.workspaceMeta = mapOf("lastWrite" to mapOf("ts" to t1, "collections" to listOf(SarimFirestoreSchema.COL_SALES)))

    assertTrue(repo.syncWithFirestore(isGated = false).isSuccess)
    val salesCursorBefore = repo.uuidRegistry.getCollectionCursor(SarimFirestoreSchema.COL_SALES)
    remote.clearCalls()

    // Remote adds s2 later; s1 is NOT returned by delta query but must stay locally!
    remote.collections[SarimFirestoreSchema.COL_SALES] = listOf(
      "s1" to saleMap("s1", "Ali", 5000.0, t1),
      "s2" to saleMap("s2", "Bilal", 7500.0, t2),
    )
    remote.workspaceMeta = mapOf("lastWrite" to mapOf("ts" to t2, "collections" to listOf(SarimFirestoreSchema.COL_SALES)))

    assertTrue(repo.syncWithFirestore(isGated = false).isSuccess)
    val queriedCols = remote.deltaFetchCalls.map { it.first }.toSet()
    assertEquals(setOf(SarimFirestoreSchema.COL_SALES, SarimFirestoreSchema.COL_DELETIONS), queriedCols)
    assertTrue(remote.fullFetchCalls.isEmpty())
    assertTrue(remote.singletonFetchCalls.isEmpty())

    val salesSince = remote.deltaFetchCalls.first { it.first == SarimFirestoreSchema.COL_SALES }.second
    assertEquals((salesCursorBefore - UuidSyncRegistry.DELTA_SKEW_OVERLAP_MS).coerceAtLeast(0L), salesSince)
    val delField = remote.deltaFetchCalls.first { it.first == SarimFirestoreSchema.COL_DELETIONS }.third
    assertEquals("tombstoned_at", delField)

    val localSaleIds = dao.getAllSales().map { it.id }.toSet()
    assertEquals(setOf("s1", "s2"), localSaleIds)
    assertNotNull(dao.getAllCustomers().firstOrNull { it.id == "c1" })
  }

  @Test
  fun failedDeltaQueryFallsBackToFullAndDoubleFailureDoesNotAdvanceCursor(): Unit = runBlocking {
    val dao = InMemorySarimDao()
    val (repo, remote) = newRepo(dao)
    val t1 = epochMillis() - 600_000L
    val t2 = t1 + 300_000L
    remote.collections[SarimFirestoreSchema.COL_SALES] = listOf("s1" to saleMap("s1", "Ali", 5000.0, t1))
    remote.workspaceMeta = mapOf("lastWrite" to mapOf("ts" to t1, "collections" to listOf(SarimFirestoreSchema.COL_SALES)))

    assertTrue(repo.syncWithFirestore(isGated = false).isSuccess)
    val cursorBefore = repo.uuidRegistry.getCollectionCursor(SarimFirestoreSchema.COL_SALES)
    remote.clearCalls()

    // Case A: delta query fails, full fallback succeeds -> s2 synced!
    remote.failDeltaCollections += SarimFirestoreSchema.COL_SALES
    remote.collections[SarimFirestoreSchema.COL_SALES] = listOf(
      "s1" to saleMap("s1", "Ali", 5000.0, t1),
      "s2" to saleMap("s2", "Umar", 4000.0, t2),
    )
    remote.workspaceMeta = mapOf("lastWrite" to mapOf("ts" to t2, "collections" to listOf(SarimFirestoreSchema.COL_SALES)))
    assertTrue(repo.syncWithFirestore(isGated = false).isSuccess)
    assertTrue(remote.fullFetchCalls.contains(SarimFirestoreSchema.COL_SALES))
    assertEquals(setOf("s1", "s2"), dao.getAllSales().map { it.id }.toSet())

    // Case B: both delta and full fail -> lastSeenWorkspaceWriteTs does NOT advance!
    val t3 = t2 + 300_000L
    remote.clearCalls()
    remote.failDeltaCollections += SarimFirestoreSchema.COL_SALES
    remote.failFullCollections += SarimFirestoreSchema.COL_SALES
    remote.workspaceMeta = mapOf("lastWrite" to mapOf("ts" to t3, "collections" to listOf(SarimFirestoreSchema.COL_SALES)))
    assertTrue(repo.syncWithFirestore(isGated = false).isSuccess)
    assertEquals(t2, repo.uuidRegistry.getLastSeenWorkspaceWriteTs())
    assertTrue(repo.uuidRegistry.getCollectionCursor(SarimFirestoreSchema.COL_SALES) >= cursorBefore)
  }

  @Test
  fun identicalRemoteRecordSkipsRedundantRoomUpsert(): Unit = runBlocking {
    val baseDao = InMemorySarimDao()
    var saleUpserts = 0
    val countingDao = object : SarimDao by baseDao {
      override suspend fun upsertSale(item: SaleTransactionEntity) {
        saleUpserts++
        baseDao.upsertSale(item)
      }
    }
    val (repo, remote) = newRepo(countingDao)
    val t1 = epochMillis() - 600_000L
    val doc = saleMap("s1", "Ali", 5000.0, t1)
    remote.collections[SarimFirestoreSchema.COL_SALES] = listOf("s1" to doc)

    repo.applyRemoteRecordSnapshot(SarimFirestoreSchema.COL_SALES, listOf("s1" to doc), emptyList(), isFullPull = false)
    assertEquals(1, saleUpserts)

    // Re-deliver identical doc -> must skip redundant Room upsert
    repo.applyRemoteRecordSnapshot(SarimFirestoreSchema.COL_SALES, listOf("s1" to doc), emptyList(), isFullPull = false)
    assertEquals(1, saleUpserts)
  }

  @Test
  fun concurrentRemotePingPreservedWhenLocalDevicePushesAnotherCollection(): Unit = runBlocking {
    val dao = InMemorySarimDao()
    val (repo, remote) = newRepo(dao)
    val t1 = epochMillis() - 600_000L
    val t2 = t1 + 200_000L
    remote.collections[SarimFirestoreSchema.COL_SALES] = listOf("s1" to saleMap("s1", "Ali", 5000.0, t1))
    remote.collections[SarimFirestoreSchema.COL_CUSTOMERS] = listOf("c1" to customerMap("c1", "Zain", t1))
    remote.workspaceMeta = mapOf("lastWrite" to mapOf("ts" to t1, "collections" to listOf(SarimFirestoreSchema.COL_SALES)))

    assertTrue(repo.syncWithFirestore(isGated = false).isSuccess)
    remote.clearCalls()

    // Device B updated `customers` remotely BEFORE Device A pushes a new local sale.
    remote.collections[SarimFirestoreSchema.COL_CUSTOMERS] = listOf(
      "c1" to customerMap("c1", "Zain", t1),
      "c2" to customerMap("c2", "Hassan", t2),
    )
    remote.workspaceMeta = mapOf("lastWrite" to mapOf("ts" to t2, "collections" to listOf(SarimFirestoreSchema.COL_CUSTOMERS)))

    // Device A creates a local pending sale and syncs (which emits lastWrite=["sales"]).
    dao.upsertSale(
      SaleTransactionEntity(
        id = "s_local",
        customerId = "c1",
        customerName = "Ali",
        mode = "SALE",
        paymentType = "CREDIT",
        quantityKg = 5.0,
        pricePerKg = 200.0,
        totalValue = 1000.0,
        dateStr = "2026-03-02",
        dateEpoch = t2,
        createdAt = t2,
        updatedAt = t2,
        syncPending = true,
      )
    )

    assertTrue(repo.syncWithFirestore(isGated = false).isSuccess)
    val queried = remote.deltaFetchCalls.map { it.first }.toSet()
    assertTrue(SarimFirestoreSchema.COL_CUSTOMERS in queried)
    assertTrue(SarimFirestoreSchema.COL_SALES in queried)
    assertFalse(SarimFirestoreSchema.COL_FACTORY in queried)
    assertNotNull(dao.getAllCustomers().firstOrNull { it.id == "c2" })
  }

  @Test
  fun targetCollectionsPingOnlyDeltaSyncsRequestedCollectionAndDeletions(): Unit = runBlocking {
    val dao = InMemorySarimDao()
    val (repo, remote) = newRepo(dao)
    val t1 = epochMillis() - 600_000L
    remote.collections[SarimFirestoreSchema.COL_SALES] = listOf("s1" to saleMap("s1", "Ali", 5000.0, t1))
    assertTrue(repo.syncWithFirestore(isGated = false).isSuccess)
    remote.clearCalls()

    val t2 = t1 + 300_000L
    remote.collections[SarimFirestoreSchema.COL_SALES] = listOf(
      "s1" to saleMap("s1", "Ali", 5000.0, t1),
      "s2" to saleMap("s2", "Sana", 3200.0, t2),
    )

    assertTrue(repo.syncWithFirestore(isGated = false, targetCollections = setOf(SarimFirestoreSchema.COL_SALES)).isSuccess)
    assertEquals(0, remote.metaFetchCount)
    assertTrue(remote.fullFetchCalls.isEmpty())
    assertEquals(setOf(SarimFirestoreSchema.COL_SALES, SarimFirestoreSchema.COL_DELETIONS), remote.deltaFetchCalls.map { it.first }.toSet())
    assertNotNull(dao.getAllSales().firstOrNull { it.id == "s2" })
  }

  private class RecordingDeltaRemote : SyncRemote {
    private val syncUser = object : SyncUser {
      override val uid: String = "admin_1"
      override val displayName: String = "Admin"
      override val email: String = "admin@sarim.test"
    }

    val collections = linkedMapOf<String, List<Pair<String, Map<String, Any>>>>()
    var workspaceMeta: Map<String, Any>? = null
    val failDeltaCollections = hashSetOf<String>()
    val failFullCollections = hashSetOf<String>()

    var metaFetchCount = 0
    val fullFetchCalls = mutableListOf<String>()
    val deltaFetchCalls = mutableListOf<Triple<String, Long, String>>()
    val singletonFetchCalls = mutableListOf<String>()

    fun clearCalls() {
      metaFetchCount = 0
      fullFetchCalls.clear()
      deltaFetchCalls.clear()
      singletonFetchCalls.clear()
    }

    override fun currentSyncUser(): SyncUser = syncUser
    override suspend fun resolveWorkspaceRootUid(): String = syncUser.uid

    override suspend fun fetchWorkspaceRootMeta(): Result<Map<String, Any>?> {
      metaFetchCount++
      return Result.success(workspaceMeta)
    }

    override suspend fun pushCollectionBatch(collectionName: String, docs: List<Pair<String, Map<String, Any?>>>): Result<Int> =
      Result.success(docs.size)

    override suspend fun pushSingletonDoc(collectionName: String, docId: String, data: Map<String, Any?>): Result<Unit> =
      Result.success(Unit)

    override suspend fun fetchSingletonDoc(collectionName: String, docId: String): Result<Map<String, Any>?> {
      singletonFetchCalls += "$collectionName/$docId"
      return Result.success(null)
    }

    override suspend fun fetchCollectionDocs(collectionName: String): Result<List<Pair<String, Map<String, Any>>>> {
      fullFetchCalls += collectionName
      if (collectionName in failFullCollections) {
        return Result.failure(RuntimeException("Simulated full fetch error for $collectionName"))
      }
      return Result.success(collections[collectionName].orEmpty())
    }

    override suspend fun fetchCollectionDocsSince(
      collectionName: String,
      sinceEpochMs: Long,
      updatedField: String,
    ): Result<List<Pair<String, Map<String, Any>>>> {
      deltaFetchCalls += Triple(collectionName, sinceEpochMs, updatedField)
      if (collectionName in failDeltaCollections) {
        return Result.failure(RuntimeException("Simulated delta error for $collectionName"))
      }
      val filtered = collections[collectionName].orEmpty().filter { (_, m) ->
        SarimFirestoreSchema.parseEpoch(m[updatedField]) >= sinceEpochMs
      }
      return Result.success(filtered)
    }

    override suspend fun fetchSingleCloudDoc(collection: String, docId: String): Result<Map<String, Any>?> =
      Result.success(null)

    override suspend fun commitCollectionChanges(collection: String, deleteIds: List<String>, writes: List<Map<String, Any?>>): Result<Int> =
      Result.success(deleteIds.size + writes.size)

    override suspend fun pushDeletionTombstones(tombstones: List<DeletionTombstoneEntity>): Result<Int> =
      Result.success(tombstones.size)

    override suspend fun purgeDeletionTombstones(): Result<Int> = Result.success(0)

    override suspend fun emitSyncUpdate(collections: Collection<String>) {
      workspaceMeta = mapOf("lastWrite" to mapOf("ts" to epochMillis(), "collections" to collections.toList()))
    }

    override suspend fun submitPendingBatch(items: List<PendingSubmitItem>, whoUid: String, whoName: String, whoEmail: String): Result<Int> =
      Result.success(items.size)

    override suspend fun loadWorkspaceAccounts(wsUid: String): Result<List<AppAccountEntity>> =
      Result.success(emptyList())

    override suspend fun fetchOwnPendingDocs(selfUid: String): Result<List<Pair<String, Map<String, Any>>>> =
      Result.success(emptyList())

    override suspend fun drainOutboxOp(op: NdappOutboxEntity, isGated: Boolean, whoUid: String, whoName: String, whoEmail: String, isEdit: Boolean): Result<Unit> =
      Result.success(Unit)

    override suspend fun discardApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String): Result<Int> =
      Result.success(items.size)

    override suspend fun commitApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String): Result<Int> =
      Result.success(items.size)

    override suspend fun deleteOwnPendingDoc(pendingId: String) {}
  }
}
