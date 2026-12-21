package com.example

import com.example.data.local.*
import com.example.data.model.FormulaIngredient
import com.example.data.remote.*
import com.example.data.repository.SarimRepository
import com.example.data.repository.SarimSyncAndBackupRepository
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class SarimSingleRecordMediaAndLinksTest {
  private val now = 1_700_000_000_000L

  private lateinit var dao: InMemorySarimDao
  private lateinit var safeReader: SafeSqliteCacheReader
  private lateinit var uuidRegistry: UuidSyncRegistry
  private lateinit var repo: SarimRepository
  private lateinit var syncRepo: SarimSyncAndBackupRepository

  @BeforeTest
  fun setUp() {
    dao = InMemorySarimDao()
    safeReader = SafeSqliteCacheReader(dao)
    uuidRegistry = UuidSyncRegistry(InMemoryKvStorePersistence())
    repo = SarimRepository(dao, safeReader, uuidRegistry)
    syncRepo = SarimSyncAndBackupRepository(dao, NoOpSyncRemote(), NoOpLastSyncStore(), safeReader, uuidRegistry)
  }

  @Test
  fun productionSaveEditDeleteRestorePreservesLightweightLinksAndFullPhotoBytes() = runBlocking {
    val store = StoreEntity(storeKey = "s1", name = "MAIN", formulaId = "f1", salePricePerKg = 500.0)
    dao.upsertStore(store)
    val mat = RawMaterialEntity(id = "mat_1", name = "Leaf", stockKg = 100.0, avgCostPerKg = 100.0, syncPending = false)
    dao.upsertRawMaterial(mat)
    val formula = FormulaEntity(
      id = "f1",
      name = "Mix 1",
      ingredientsJson = JsonCodecs.encodeIngredients(listOf(FormulaIngredient("MATERIAL", mat.id, "Leaf", 2.0))),
      additionalCostPerUnit = 20.0,
      unitsAvailable = 10.0,
    )
    dao.upsertFormula(formula)
    dao.clearOutbox()

    val dataUrl = "data:image/jpeg;base64,PROD_REAL_BYTES"
    repo.saveProductionEntry(
      editingId = null,
      dateEpoch = now,
      store = store,
      formula = formula,
      grossKg = 12.0,
      containerKg = 2.0,
      unitsUsed = 5.0,
      unitCost = 100.0,
      photoUris = listOf(dataUrl),
    )

    val prod = dao.getAllProductionEntries().single()
    val pKey = "prod:${prod.id}:0"
    val ob = dao.getOutboxAll()
    assertEquals(1, ob.size)
    assertEquals(SarimFirestoreSchema.COL_PRODUCTION, ob.single().collection)
    // Firestore payload stores lightweight photoKey instead of inline base64 data URL
    val payload = SarimFirestoreSchema.productionToMap(prod)
    assertEquals(listOf(pKey), payload["photoKeys"])
    // Full image bytes stored separately in photos table
    assertEquals(dataUrl, dao.getPhotoData(pKey))

    // Editing while passing the photoKey string must NOT overwrite the real bytes
    repo.saveProductionEntry(
      editingId = prod.id,
      dateEpoch = now,
      store = store,
      formula = formula,
      grossKg = 13.0,
      containerKg = 2.0,
      unitsUsed = 5.0,
      unitCost = 100.0,
      photoUris = listOf(pKey),
    )
    assertEquals(dataUrl, dao.getPhotoData(pKey))

    // Soft-delete preserves bytes locally and marks photo deleted
    repo.deleteProductionEntry(prod.id)
    val deletedPhoto = dao.getAllPhotos().single { it.photoKey == pKey }
    assertTrue(deletedPhoto.deleted)
    assertEquals(dataUrl, deletedPhoto.data)
    assertNull(dao.getPhotoData(pKey))

    // Recycle Bin restore brings back both entry and photo
    syncRepo.restoreRecycleBinItems(listOf("PRODUCTION:${prod.id}"))
    assertFalse(dao.getAllProductionEntries().single { it.id == prod.id }.isDeleted)
    assertEquals(dataUrl, dao.getPhotoData(pKey))
  }

  @Test
  fun paymentExpensePhotoSurvivesDeleteRestoreAndIsPurgedOnHardDelete() = runBlocking {
    val dataUrl = "data:image/jpeg;base64,EXPENSE_RECEIPT"
    val tx = repo.savePaymentTransaction(
      editingId = null,
      dateEpoch = now,
      type = "EXPENSE",
      name = "Fuel",
      amount = 500.0,
      description = "Delivery van",
      photoUri = dataUrl,
      addToLedger = false,
    )
    assertNull(tx.expenseId, "New expense must not create a mirror expenseId")
    val pKey = "expense:${tx.id}"
    assertEquals(dataUrl, dao.getPhotoData(pKey))

    val ob = dao.getOutboxAll()
    assertEquals(1, ob.size)
    assertEquals(SarimFirestoreSchema.COL_TRANSACTIONS, ob.single().collection)
    assertEquals(tx.id, ob.single().docId)

    // Editing with photoKey reference preserves bytes
    repo.savePaymentTransaction(
      editingId = tx.id,
      dateEpoch = now,
      type = "EXPENSE",
      name = "Fuel",
      amount = 550.0,
      description = "Delivery van",
      photoUri = pKey,
      addToLedger = false,
    )
    assertEquals(dataUrl, dao.getPhotoData(pKey))

    // Soft-delete routes through Recycle Bin & marks canonical expense:<txId> photo deleted while keeping bytes
    repo.deletePaymentTransaction(tx.id)
    assertTrue(dao.getAllPaymentTransactions().single { it.id == tx.id }.isDeleted)
    val softDelPhoto = dao.getAllPhotos().single { it.photoKey == pKey }
    assertTrue(softDelPhoto.deleted)
    assertEquals(dataUrl, softDelPhoto.data)

    // Restore brings back tx AND its canonical photo
    syncRepo.restoreRecycleBinItems(listOf("PAYMENT:${tx.id}"))
    assertFalse(dao.getAllPaymentTransactions().single { it.id == tx.id }.isDeleted)
    assertEquals(dataUrl, dao.getPhotoData(pKey))

    // Soft-delete then permanently purge removes photo completely
    repo.deletePaymentTransaction(tx.id)
    syncRepo.purgeRecycleBinItem("PAYMENT:${tx.id}")
    assertTrue(dao.getAllPhotos().none { it.photoKey == pKey })
  }

  @Test
  fun paymentTransferCanonicalRenamePhotoLifecycleAndHardDelete() = runBlocking {
    val cash = repo.savePaymentEntity(
      editingId = null, name = "Cash", phone = "", wallet = "", ledgerPage = "",
      openingType = "DEBIT", openingAmount = 5000.0, photoUri = "",
    )
    val bank = repo.savePaymentEntity(
      editingId = null, name = "Bank", phone = "", wallet = "", ledgerPage = "",
      openingType = "NONE", openingAmount = 0.0, photoUri = "",
    )
    dao.clearOutbox()

    val dataUrl = "data:image/jpeg;base64,TRANSFER_SLIP"
    repo.savePaymentTransfer(cash, bank, now, 1000.0, "deposit", dataUrl)
    val tr = dao.getAllPaymentTransfers().single()
    val pKey = "expense:${tr.id}"
    assertEquals(dataUrl, dao.getPhotoData(pKey))

    val createOutbox = dao.getOutboxAll()
    assertEquals(1, createOutbox.size)
    assertEquals(tr.id, createOutbox.single().docId)
    dao.clearOutbox()

    // Renaming an entity patches the CANONICAL single transfer doc (tr.id), never legacy outDocId/inDocId
    dao.upsertPaymentTransfer(tr.copy(syncPending = false))
    repo.savePaymentEntity(
      editingId = bank.id, name = "Main Bank", phone = "", wallet = "", ledgerPage = "",
      openingType = "NONE", openingAmount = 0.0, photoUri = "",
    )
    val trPatches = dao.getOutboxAll().filter { it.collection == SarimFirestoreSchema.COL_TRANSACTIONS }
    assertEquals(1, trPatches.size)
    assertEquals(tr.id, trPatches.single().docId)

    // Delete marks canonical photo deleted with bytes kept locally
    repo.deletePaymentTransfer(tr.id)
    assertTrue(dao.getAllPaymentTransfers().single { it.id == tr.id }.isDeleted)
    val softDelPhoto = dao.getAllPhotos().single { it.photoKey == pKey }
    assertTrue(softDelPhoto.deleted)
    assertEquals(dataUrl, softDelPhoto.data)

    // Restore brings back transfer and photo
    syncRepo.restoreRecycleBinItems(listOf("PAYMENT_TRANSFER:${tr.id}"))
    assertFalse(dao.getAllPaymentTransfers().single { it.id == tr.id }.isDeleted)
    assertEquals(dataUrl, dao.getPhotoData(pKey))

    // Hard delete purges canonical photo AND enqueues cloud delete for canonical transfer id
    repo.deletePaymentTransfer(tr.id)
    dao.clearOutbox()
    syncRepo.purgeRecycleBinItem("PAYMENT_TRANSFER:${tr.id}")
    assertTrue(dao.getAllPhotos().none { it.photoKey == pKey })
    assertTrue(
      dao.getOutboxAll().any {
        it.action == "delete" && it.collection == SarimFirestoreSchema.COL_TRANSACTIONS && it.docId == tr.id
      }
    )
  }

  @Test
  fun remoteSyncReattachesAndPreservesExpensePhotosOnTransactionsAndTransfers() = runBlocking {
    val tx = PaymentTransactionEntity(
      id = "pay_remote_1", dateEpoch = now, type = "EXPENSE",
      entityOrExpenseName = "Rent", amount = 2000.0, dateStr = "2023-11-14",
      photoUri = "", isExpense = true, syncPending = false, createdAt = now, updatedAt = now,
    )
    val tr = PaymentTransferEntity(
      id = "trf_remote_1", dateEpoch = now, fromEntityId = "e1", fromEntityName = "Cash",
      toEntityId = "e2", toEntityName = "Bank", amount = 500.0, note = "test",
      dateStr = "2023-11-14", outDocId = "trf_remote_1", inDocId = "trf_remote_1",
      photoUri = "", syncPending = false, createdAt = now, updatedAt = now,
    )
    dao.upsertPaymentTransaction(tx)
    dao.upsertPaymentTransfer(tr)

    // Incoming photo docs attach pKey onto both records
    syncRepo.applyRemotePhotoChanges(
      docs = listOf(
        SarimFirestoreSchema.photoDocId("expense:${tx.id}") to mapOf(
          "key" to "expense:${tx.id}", "data" to "data:image/jpeg;base64,TX_REMOTE", "deleted" to false, "updatedAt" to now,
        ),
        SarimFirestoreSchema.photoDocId("expense:${tr.id}") to mapOf(
          "key" to "expense:${tr.id}", "data" to "data:image/jpeg;base64,TR_REMOTE", "deleted" to false, "updatedAt" to now,
        ),
      ),
      removedIds = emptyList(),
    )
    assertEquals("expense:${tx.id}", dao.getAllPaymentTransactions().single { it.id == tx.id }.photoUri)
    assertEquals("expense:${tr.id}", dao.getAllPaymentTransfers().single { it.id == tr.id }.photoUri)

    // Subsequent remote COL_TRANSACTIONS pull without photoUri must NOT wipe photoUri
    val txCloud = SarimFirestoreSchema.transactionToMap(tx.copy(updatedAt = now + 5000))
      .entries.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
    val trCloud = SarimFirestoreSchema.paymentTransferToSingleMap(tr.copy(updatedAt = now + 5000)).second
      .entries.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
    syncRepo.applyRemoteRecordSnapshot(
      collection = SarimFirestoreSchema.COL_TRANSACTIONS,
      docs = listOf(tx.id to txCloud, tr.id to trCloud),
      removedIds = emptyList(),
      isFullPull = false,
    )
    assertEquals("expense:${tx.id}", dao.getAllPaymentTransactions().single { it.id == tx.id }.photoUri)
    assertEquals("expense:${tr.id}", dao.getAllPaymentTransfers().single { it.id == tr.id }.photoUri)
  }

  private class NoOpLastSyncStore : LastSyncStore {
    private val map = mutableMapOf<String, Long>()
    override fun getLastSync(key: String): Long = map[key] ?: 0L
    override fun setLastSync(key: String, timestamp: Long) { map[key] = timestamp }
  }

  private class NoOpSyncRemote : SyncRemote {
    private val syncUser = object : SyncUser {
      override val uid: String = "admin_1"
      override val displayName: String = "Admin"
      override val email: String = "admin@sarim.test"
    }
    override fun currentSyncUser(): SyncUser = syncUser
    override suspend fun resolveWorkspaceRootUid(): String = syncUser.uid
    override suspend fun pushCollectionBatch(collectionName: String, docs: List<Pair<String, Map<String, Any?>>>) = Result.success(docs.size)
    override suspend fun pushSingletonDoc(collectionName: String, docId: String, data: Map<String, Any?>) = Result.success(Unit)
    override suspend fun fetchSingletonDoc(collectionName: String, docId: String) = Result.success<Map<String, Any>?>(null)
    override suspend fun fetchCollectionDocs(collectionName: String) = Result.success<List<Pair<String, Map<String, Any>>>>(emptyList())
    override suspend fun fetchSingleCloudDoc(collection: String, docId: String) = Result.success<Map<String, Any>?>(null)
    override suspend fun commitCollectionChanges(collection: String, deleteIds: List<String>, writes: List<Map<String, Any?>>) = Result.success(0)
    override suspend fun pushDeletionTombstones(tombstones: List<DeletionTombstoneEntity>) = Result.success(tombstones.size)
    override suspend fun purgeDeletionTombstones() = Result.success(0)
    override suspend fun emitSyncUpdate(collections: Collection<String>) {}
    override suspend fun submitPendingBatch(items: List<PendingSubmitItem>, whoUid: String, whoName: String, whoEmail: String) = Result.success(items.size)
    override suspend fun loadWorkspaceAccounts(wsUid: String) = Result.success<List<AppAccountEntity>>(emptyList())
    override suspend fun fetchOwnPendingDocs(selfUid: String) = Result.success<List<Pair<String, Map<String, Any>>>>(emptyList())
    override suspend fun drainOutboxOp(op: NdappOutboxEntity, isGated: Boolean, whoUid: String, whoName: String, whoEmail: String, isEdit: Boolean) = Result.success(Unit)
    override suspend fun discardApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String) = Result.success(items.size)
    override suspend fun commitApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String) = Result.success(items.size)
    override suspend fun deleteOwnPendingDoc(pendingId: String) {}
  }
}
