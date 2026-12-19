package com.example

import com.example.data.local.*
import com.example.data.remote.*
import com.example.data.repository.RecycleBinRecord
import com.example.data.repository.SarimRepository
import com.example.data.repository.SarimSyncAndBackupRepository
import com.example.viewmodel.SarimMetricsEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimDeleteIsolationAndPaymentsTest {

  private lateinit var dao: InMemorySarimDao
  private lateinit var safeReader: SafeSqliteCacheReader
  private lateinit var uuidReg: UuidSyncRegistry
  private lateinit var repo: SarimRepository
  private lateinit var remote: FakeSyncRemote
  private lateinit var syncRepo: SarimSyncAndBackupRepository

  @Before
  fun setUp() {
    dao = InMemorySarimDao()
    safeReader = SafeSqliteCacheReader(dao)
    uuidReg = UuidSyncRegistry(InMemoryKvStorePersistence())
    repo = SarimRepository(dao, safeReader, uuidReg)
    remote = FakeSyncRemote()
    val lastSync = object : LastSyncStore {
      override suspend fun setLastSync(millis: Long) {}
    }
    syncRepo = SarimSyncAndBackupRepository(dao, remote, lastSync, safeReader, uuidReg)
  }

  @Test
  fun softDeletedEntity_staysDeletedOnPullWhenTimestampMissingOrStale_andRestoresWhenNewer() = runBlocking {
    val entId = "ent_mulvi_1"
    val createdAt = 1_000_000L
    val deletedAt = 2_000_000L

    // Locally deleted & already synced (syncPending = false), AND suppose deletion tombstone expired/missing
    dao.upsertPaymentEntity(
      PaymentEntityRecord(
        id = entId,
        name = "MULVI ABDURAHMAN",
        phone = "03339745703",
        createdAt = createdAt,
        updatedAt = deletedAt,
        isDeleted = true,
        deletedAt = deletedAt,
        syncPending = false,
      )
    )

    // 1. Remote doc returns with NO updatedAt (legacy doc missing timestamps)
    syncRepo.applyRemoteRecordSnapshot(
      collection = SarimFirestoreSchema.COL_ENTITIES,
      docs = listOf(
        entId to mapOf(
          "id" to entId,
          "name" to "MULVI ABDURAHMAN",
          "phone" to "03339745703",
          "type" to "payee",
        )
      ),
      removedIds = emptyList(),
      isFullPull = true,
    )
    assertTrue(
      "Entity deleted locally must not resurrect when cloud doc lacks updatedAt",
      dao.getAllPaymentEntities().first { it.id == entId }.isDeleted,
    )

    // 2. Remote doc returns with older or equal updatedAt
    syncRepo.applyRemoteRecordSnapshot(
      collection = SarimFirestoreSchema.COL_ENTITIES,
      docs = listOf(
        entId to mapOf(
          "id" to entId,
          "name" to "MULVI ABDURAHMAN",
          "phone" to "03339745703",
          "updatedAt" to deletedAt,
        )
      ),
      removedIds = emptyList(),
      isFullPull = false,
    )
    assertTrue(
      "Entity deleted locally must not resurrect on equal/stale updatedAt",
      dao.getAllPaymentEntities().first { it.id == entId }.isDeleted,
    )

    // 3. Intentional cross-device restore: newer updatedAt and no tombstone
    val restoredAt = deletedAt + 50_000L
    syncRepo.applyRemoteRecordSnapshot(
      collection = SarimFirestoreSchema.COL_ENTITIES,
      docs = listOf(
        entId to mapOf(
          "id" to entId,
          "name" to "MULVI ABDURAHMAN",
          "phone" to "03339745703",
          "updatedAt" to restoredAt,
        )
      ),
      removedIds = emptyList(),
      isFullPull = false,
    )
    val restored = dao.getAllPaymentEntities().first { it.id == entId }
    assertFalse("Intentional newer cloud restore should restore the entity", restored.isDeleted)
    assertEquals(restoredAt, restored.updatedAt)
  }

  @Test
  fun deleteForeverRecycleItem_blocksResurrectionBeforeOutboxDrainAndAfterDlq() = runBlocking {
    val entId = "ent_forever_1"
    val now = 3_000_000L
    dao.upsertPaymentEntity(
      PaymentEntityRecord(
        id = entId,
        name = "STALE ENTITY",
        createdAt = 1_000_000L,
        updatedAt = now,
        isDeleted = true,
        deletedAt = now,
        syncPending = false,
      )
    )
    dao.upsertDeletion(
      DeletionTombstoneEntity(
        id = entId,
        recordId = entId,
        collection = SarimFirestoreSchema.COL_ENTITIES,
        recordType = "entity",
        deletedAt = now,
        expiresAt = now + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS,
        syncedToCloud = true,
      )
    )

    val item = RecycleBinRecord(
      id = entId,
      tabCategory = "Payments Tab",
      title = "Entity: STALE ENTITY",
      subtitle = "payee",
      amountText = "Rs 0",
      deletedAt = now,
      entityType = "ENTITY",
    )
    syncRepo.deleteForeverRecycleItem(item)

    // Local entity & tombstone are gone, and outbox has delete for both COL_ENTITIES and COL_DELETIONS
    assertTrue(dao.getAllPaymentEntities().none { it.id == entId })
    assertTrue(dao.getAllDeletions().none { it.id == entId })
    val outboxOps = dao.getOutboxAll()
    assertTrue(outboxOps.any { it.action == "delete" && it.collection == SarimFirestoreSchema.COL_ENTITIES && it.docId == entId })
    assertTrue(outboxOps.any { it.action == "delete" && it.collection == SarimFirestoreSchema.COL_DELETIONS && it.docId == entId })

    // 1. Before outbox drains, a snapshot from Firestore still contains the stale entity doc
    syncRepo.applyRemoteRecordSnapshot(
      collection = SarimFirestoreSchema.COL_ENTITIES,
      docs = listOf(
        entId to mapOf(
          "id" to entId,
          "name" to "STALE ENTITY",
          "updatedAt" to now + 10_000L,
        )
      ),
      removedIds = emptyList(),
      isFullPull = true,
    )
    assertTrue(
      "Hard-deleted entity must not resurrect from snapshot before outbox drains",
      dao.getAllPaymentEntities().none { it.id == entId },
    )

    // 2. Move outbox op to FailedOpsQueue (DLQ) and clear outbox, mimicking exhausted retries
    val entDeleteOp = dao.getOutboxAll().first { it.collection == SarimFirestoreSchema.COL_ENTITIES && it.docId == entId }
    syncRepo.failedOps.add(entDeleteOp, "permission-denied", now + 100L)
    assertFalse(dao.getOutboxAll().any { it.collection == SarimFirestoreSchema.COL_ENTITIES && it.docId == entId })

    syncRepo.applyRemoteRecordSnapshot(
      collection = SarimFirestoreSchema.COL_ENTITIES,
      docs = listOf(
        entId to mapOf(
          "id" to entId,
          "name" to "STALE ENTITY",
          "updatedAt" to now + 20_000L,
        )
      ),
      removedIds = emptyList(),
      isFullPull = false,
    )
    assertTrue(
      "Hard-deleted entity must not resurrect when delete op is parked in FailedOpsQueue",
      dao.getAllPaymentEntities().none { it.id == entId },
    )

    // 3. Even after DLQ dismiss (simulating outbox+DLQ empty, only persistent hard_deleted_ids guard remains)
    syncRepo.failedOps.dismiss(entDeleteOp.id)
    syncRepo.applyRemoteRecordSnapshot(
      collection = SarimFirestoreSchema.COL_ENTITIES,
      docs = listOf(
        entId to mapOf(
          "id" to entId,
          "name" to "STALE ENTITY",
          "updatedAt" to now + 30_000L,
        )
      ),
      removedIds = emptyList(),
      isFullPull = true,
    )
    assertTrue(
      "Hard-deleted entity must stay blocked by persistent hard_deleted_ids guard",
      dao.getAllPaymentEntities().none { it.id == entId },
    )
  }

  @Test
  fun applyRemoteDeletionsSnapshot_preservesPendingOutboxAndUnsyncedTombstones() = runBlocking {
    val now = 4_000_000L
    dao.upsertDeletion(
      DeletionTombstoneEntity(
        id = "unsynced_del",
        recordId = "unsynced_del",
        collection = SarimFirestoreSchema.COL_ENTITIES,
        recordType = "entity",
        deletedAt = now,
        expiresAt = now + 86_400_000L,
        syncedToCloud = false,
      )
    )
    dao.upsertDeletion(
      DeletionTombstoneEntity(
        id = "pending_outbox_del",
        recordId = "pending_outbox_del",
        collection = SarimFirestoreSchema.COL_ENTITIES,
        recordType = "entity",
        deletedAt = now,
        expiresAt = now + 86_400_000L,
        syncedToCloud = true,
      )
    )
    dao.insertOutbox(
      NdappOutboxEntity(
        id = "ob_del_1",
        action = "delete",
        collection = SarimFirestoreSchema.COL_ENTITIES,
        docId = "pending_outbox_del",
        payload = null,
        createdAt = now,
      )
    )
    dao.upsertDeletion(
      DeletionTombstoneEntity(
        id = "remote_removed_del",
        recordId = "remote_removed_del",
        collection = SarimFirestoreSchema.COL_ENTITIES,
        recordType = "entity",
        deletedAt = now,
        expiresAt = now + 86_400_000L,
        syncedToCloud = true,
      )
    )

    syncRepo.applyRemoteDeletionsSnapshot(
      upserts = emptyList(),
      removedIds = listOf("unsynced_del", "pending_outbox_del", "remote_removed_del"),
      now = now,
    )

    val remaining = dao.getAllDeletionRefs().map { it.id }.toSet()
    assertTrue("Unsynced tombstone must be preserved", "unsynced_del" in remaining)
    assertTrue("Tombstone with pending outbox delete must be preserved", "pending_outbox_del" in remaining)
    assertFalse("Synced tombstone removed remotely should be deleted", "remote_removed_del" in remaining)
  }

  @Test
  fun deduplicateAllData_queuesOutboxDeletesWithAccurateCollections() = runBlocking {
    dao.upsertCustomer(CustomerEntity(id = "rep_keep", name = "Same Rep", isRepCustomer = true, updatedAt = 200L))
    dao.upsertCustomer(CustomerEntity(id = "rep_dup", name = "Same Rep", isRepCustomer = true, updatedAt = 100L))
    dao.upsertCustomer(CustomerEntity(id = "cust_keep", name = "Same Direct", isRepCustomer = false, updatedAt = 200L))
    dao.upsertCustomer(CustomerEntity(id = "cust_dup", name = "Same Direct", isRepCustomer = false, updatedAt = 100L))
    dao.upsertPaymentEntity(PaymentEntityRecord(id = "ent_keep", name = "Same Entity", updatedAt = 200L))
    dao.upsertPaymentEntity(PaymentEntityRecord(id = "ent_dup", name = "Same Entity", updatedAt = 100L))

    val removed = syncRepo.deduplicateAllData()
    assertEquals(3, removed)

    val outbox = dao.getOutboxAll()
    assertTrue(outbox.any { it.action == "delete" && it.collection == SarimFirestoreSchema.COL_CLIENTS && it.docId == "rep_dup" })
    assertTrue(outbox.any { it.action == "delete" && it.collection == SarimFirestoreSchema.COL_CUSTOMERS && it.docId == "cust_dup" })
    assertTrue(outbox.any { it.action == "delete" && it.collection == SarimFirestoreSchema.COL_ENTITIES && it.docId == "ent_dup" })
  }

  @Test
  fun operatingExpenseCategoryLifecycle_prunesOnDeleteAndEdit_blocksStaleCloudMerge_andRestoresFromRecycleBin() = runBlocking {
    val today = 5_000_000L
    // Seed cash-in-hand so restoring a deleted Rs 600 expense from Recycle Bin passes cash validation
    dao.upsertPaymentTransaction(
      PaymentTransactionEntity(
        id = "cash_seed_1",
        dateEpoch = today,
        type = "PAYMENT_IN",
        entityOrExpenseName = "Cash Seed",
        amount = 2000.0,
        isPayable = false,
        createdAt = today,
        updatedAt = today,
      )
    )
    // Seed initial categories
    repo.initDefaults()
    assertEquals(listOf("Operating Expense"), currentCategories())

    // Create Operating Expense for MUMTAZ AHMADANI
    val savedTx = repo.savePaymentTransaction(
      editingId = null,
      dateEpoch = today,
      type = "EXPENSE",
      name = "MUMTAZ AHMADANI",
      amount = 500.0,
      description = "Fuel",
      photoUri = "",
      addToLedger = false,
      category = "MUMTAZ AHMADANI",
    )
    assertTrue("MUMTAZ AHMADANI" in currentCategories())

    // Editing it to a different expense name should prune old name and keep new name
    val editedTx = repo.savePaymentTransaction(
      editingId = savedTx.id,
      dateEpoch = today,
      type = "EXPENSE",
      name = "NEW EXPENSE",
      amount = 600.0,
      description = "Fuel updated",
      photoUri = "",
      addToLedger = false,
      category = "NEW EXPENSE",
    )
    assertFalse("Old edited-away category should be pruned", currentCategories().any { it.equals("MUMTAZ AHMADANI", true) })
    assertTrue("New expense category should remain", currentCategories().any { it.equals("NEW EXPENSE", true) })

    // Deleting the expense removes NEW EXPENSE from categories
    repo.deletePaymentTransaction(editedTx.id)
    assertFalse("Deleted expense category must be pruned immediately", currentCategories().any { it.equals("NEW EXPENSE", true) })
    assertEquals(listOf("Operating Expense"), currentCategories())

    // Cloud pushes newer category list without deleted name: local must NOT union-merge deleted categories back
    val newerTs = System.currentTimeMillis() + 50_000L
    dao.deleteKv("${SarimFirestoreSchema.COL_CATEGORIES}_dirty")
    dao.upsertKv(
      KvStoreEntity(
        fullKey = SarimFirestoreSchema.COL_CATEGORIES,
        userKey = SarimFirestoreSchema.COL_CATEGORIES,
        collection = SarimFirestoreSchema.COL_CATEGORIES,
        rowType = "settings",
        value = JsonCodecs.encodeStrings(listOf("Operating Expense", "STALE OLD CAT")),
        ts = 100L,
        createdAt = 100L,
      )
    )
    syncRepo.applyRemoteCategoryDoc(
      catCol = SarimFirestoreSchema.COL_CATEGORIES,
      doc = mapOf(
        SarimFirestoreSchema.COL_CATEGORIES to listOf("Operating Expense"),
        "${SarimFirestoreSchema.COL_CATEGORIES}_timestamp" to newerTs,
      ),
      now = newerTs,
    )
    assertEquals(listOf("Operating Expense"), currentCategories())

    // If cloud categories/list still carried deleted NEW EXPENSE, realtime doc application strips known deleted names
    syncRepo.applyRemoteCategoryDoc(
      catCol = SarimFirestoreSchema.COL_CATEGORIES,
      doc = mapOf(
        SarimFirestoreSchema.COL_CATEGORIES to listOf("Operating Expense", "NEW EXPENSE"),
        "${SarimFirestoreSchema.COL_CATEGORIES}_timestamp" to (newerTs + 10_000L),
      ),
      now = newerTs + 10_000L,
    )
    assertEquals(listOf("Operating Expense"), currentCategories())

    // Restoring the deleted expense from Recycle Bin brings back its category
    syncRepo.restoreRecycleItem(
      RecycleBinRecord(
        id = editedTx.id,
        tabCategory = "Payments Tab",
        title = "EXPENSE: NEW EXPENSE",
        subtitle = "Fuel updated",
        amountText = "Rs 600.0",
        deletedAt = today,
        entityType = "PAYMENT",
      )
    )
    assertTrue("Restoring expense should restore its dropdown category", currentCategories().any { it.equals("NEW EXPENSE", true) })

    // initDefaults prunes orphaned categories left over in kv_store
    dao.upsertKv(
      KvStoreEntity(
        fullKey = SarimFirestoreSchema.COL_CATEGORIES,
        userKey = SarimFirestoreSchema.COL_CATEGORIES,
        collection = SarimFirestoreSchema.COL_CATEGORIES,
        rowType = "settings",
        value = JsonCodecs.encodeStrings(listOf("Operating Expense", "NEW EXPENSE", "ORPHAN GHOST")),
        ts = System.currentTimeMillis(),
        createdAt = today,
      )
    )
    repo.initDefaults()
    assertFalse("initDefaults must prune orphaned categories", currentCategories().any { it.equals("ORPHAN GHOST", true) })
    assertTrue("Active category must be retained by initDefaults", currentCategories().any { it.equals("NEW EXPENSE", true) })
  }

  @Test
  fun categorySanitization_unwrapsCategoryMaps_excludesCashFlowTypes_andSelfHealsCorruptedKvStore() = runBlocking {
    val now = System.currentTimeMillis()
    // 1. Pre-corrupted kv_store strings produced by previous Map.toString() bug
    dao.upsertKv(
      KvStoreEntity(
        fullKey = SarimFirestoreSchema.COL_CATEGORIES,
        userKey = SarimFirestoreSchema.COL_CATEGORIES,
        collection = SarimFirestoreSchema.COL_CATEGORIES,
        rowType = "settings",
        value = JsonCodecs.encodeStrings(
          listOf(
            "{color=#3b82f6, name=Operating Expense, id=operating}",
            "{color=#10b981, name=Payment IN, id=in}",
            "{color=#ef4444, name=Payment OUT, id=out}",
            "{color=#8b5cf6, name=Fuel & Oil, id=fuel_oil}",
          )
        ),
        ts = now,
        createdAt = now,
      )
    )
    dao.upsertKv(
      KvStoreEntity(
        fullKey = SarimFirestoreSchema.COL_FIELD_EXP_CATS,
        userKey = SarimFirestoreSchema.COL_FIELD_EXP_CATS,
        collection = SarimFirestoreSchema.COL_FIELD_EXP_CATS,
        rowType = "settings",
        value = JsonCodecs.encodeStrings(listOf("{id=fuel, name=Fuel, color=#111}", "Toll")),
        ts = now,
        createdAt = now,
      )
    )
    dao.upsertKv(
      KvStoreEntity(
        fullKey = "reps",
        userKey = "reps",
        collection = SarimFirestoreSchema.COL_SETTINGS,
        rowType = "settings",
        value = JsonCodecs.encodeStrings(listOf("{name=Zeeshan, id=rep_1}")),
        ts = now,
        createdAt = now,
      )
    )

    // UI decoder must immediately sanitize corrupted entries without waiting for initDefaults
    val decodedImmediate = JsonCodecs.decodeNamedStrings(
      safeReader.getKvByUserKeyOnce(SarimFirestoreSchema.COL_CATEGORIES)?.value ?: "[]",
      excludeCashFlowTypes = true,
    )
    assertEquals(listOf("Operating Expense", "Fuel & Oil"), decodedImmediate)

    // initDefaults scrubs persisted corrupted kv_store entries
    dao.upsertPaymentTransaction(
      PaymentTransactionEntity(
        id = "exp_fuel_1",
        dateEpoch = now,
        type = "EXPENSE",
        entityOrExpenseName = "Fuel & Oil",
        amount = 100.0,
        createdAt = now,
        updatedAt = now,
      )
    )
    repo.initDefaults()
    assertEquals(listOf("Operating Expense", "Fuel & Oil"), currentCategories())
    assertEquals(
      listOf("Fuel", "Toll"),
      JsonCodecs.decodeStrings(safeReader.getKvByUserKeyOnce(SarimFirestoreSchema.COL_FIELD_EXP_CATS)?.value ?: "[]"),
    )
    assertEquals(listOf("Zeeshan"), repo.getSalesReps())

    // 2. Remote Firestore category doc containing Map objects must unwrap cleanly and strip in/out types
    val remoteTs = now + 20_000L
    dao.deleteKv("${SarimFirestoreSchema.COL_CATEGORIES}_dirty")
    syncRepo.applyRemoteCategoryDoc(
      catCol = SarimFirestoreSchema.COL_CATEGORIES,
      doc = mapOf(
        SarimFirestoreSchema.COL_CATEGORIES to listOf(
          mapOf("color" to "#3b82f6", "name" to "Operating Expense", "id" to "operating"),
          mapOf("color" to "#10b981", "name" to "Payment IN", "id" to "in"),
          mapOf("color" to "#ef4444", "name" to "Payment OUT", "id" to "out"),
          mapOf("color" to "#f59e0b", "name" to "Office Rent", "id" to "rent"),
          "Ggg",
        ),
        "${SarimFirestoreSchema.COL_CATEGORIES}_timestamp" to remoteTs,
      ),
      now = remoteTs,
    )
    val afterRemote = currentCategories()
    assertTrue("Operating Expense should be present", "Operating Expense" in afterRemote)
    assertTrue("Office Rent should be unwrapped from Map", "Office Rent" in afterRemote)
    assertTrue("Plain string category Ggg should be retained", "Ggg" in afterRemote)
    assertFalse("Payment IN must not appear in expense categories", afterRemote.any { it.equals("Payment IN", true) })
    assertFalse("Payment OUT must not appear in expense categories", afterRemote.any { it.equals("Payment OUT", true) })
    assertTrue("No raw {color=...} strings may remain", afterRemote.none { it.contains("{") || it.contains("color=") })

    // 3. Backup restore containing JSON objects for categories/field_expense_categories/commission_categories/reps
    val backupJson = """
      {
        "categories": [
          {"id": "operating", "name": "Operating Expense", "color": "#3b82f6"},
          {"id": "in", "name": "Payment IN", "color": "#10b981"},
          {"id": "out", "name": "Payment OUT", "color": "#ef4444"},
          {"id": "util", "name": "Electricity", "color": "#22c55e"}
        ],
        "commission_categories": [
          {"id": "comm1", "name": "Bonus Commission"}
        ]
      }
    """.trimIndent()
    syncRepo.restoreBackupJson(backupJson, markPending = false).getOrThrow()
    val afterBackupCats = currentCategories()
    assertTrue("Electricity should be unwrapped from backup JSONObject", "Electricity" in afterBackupCats)
    assertFalse("Payment IN must stay excluded after backup restore", afterBackupCats.any { it.equals("Payment IN", true) })
    assertTrue(
      "Bonus Commission should be unwrapped from backup JSONObject",
      "Bonus Commission" in JsonCodecs.decodeStrings(safeReader.getKvByUserKeyOnce(SarimFirestoreSchema.COL_COMM_CATS)?.value ?: "[]"),
    )

    // 4. Remote mappers unwrap category maps on expense/transaction/entity docs
    val mappedExpense = SarimFirestoreSchema.mapToExpense(
      "exp_map_1",
      mapOf(
        "name" to "Shop Rent",
        "amount" to 500.0,
        "date" to "2026-12-01",
        "category" to mapOf("id" to "rent", "name" to "Office Rent", "color" to "#3b82f6"),
      ),
    )
    assertEquals("Office Rent", mappedExpense?.category)
  }

  @Test
  fun deletedExpenseArtifacts_neverLeakViaOrphanedExpensesEntitiesOrDirtyCategorySync() = runBlocking {
    val now = System.currentTimeMillis()

    // 1. Deleted tx "Ggg" whose mirror ExpenseRecordEntity and legacy isExpenseEntity stayed non-deleted
    dao.upsertPaymentTransaction(
      PaymentTransactionEntity(
        id = "pay_ggg",
        dateEpoch = now,
        type = "EXPENSE",
        entityOrExpenseName = "Ggg",
        amount = 450.0,
        expenseId = "exp_ggg",
        category = "Ggg",
        isExpense = true,
        isDeleted = true,
        deletedAt = now,
        createdAt = now,
        updatedAt = now,
      )
    )
    dao.upsertExpense(
      ExpenseRecordEntity(
        id = "exp_ggg",
        name = "Ggg",
        amount = 450.0,
        date = "2026-12-01",
        dateEpoch = now,
        category = "operating",
        isDeleted = false,
        createdAt = now,
        updatedAt = now,
      )
    )
    dao.upsertPaymentEntity(
      PaymentEntityRecord(
        id = "ent_exp_ggg",
        name = "Ggg",
        currentBalance = 0.0,
        type = "payee",
        isExpenseEntity = true,
        isDeleted = false,
        createdAt = now,
        updatedAt = now,
      )
    )
    dao.upsertKv(
      KvStoreEntity(
        fullKey = SarimFirestoreSchema.COL_CATEGORIES,
        userKey = SarimFirestoreSchema.COL_CATEGORIES,
        collection = SarimFirestoreSchema.COL_CATEGORIES,
        rowType = "settings",
        value = JsonCodecs.encodeStrings(listOf("Operating Expense", "Ggg")),
        ts = now,
        createdAt = now,
      )
    )

    // Even BEFORE initDefaults cleanup, metrics engine ignores orphaned mirror exp_ggg
    val preSnap = SarimMetricsEngine.compute(
      stores = emptyList(),
      materials = emptyList(),
      formulas = emptyList(),
      production = emptyList(),
      sales = emptyList(),
      customers = emptyList(),
      entities = dao.getAllPaymentEntities(),
      payments = dao.getAllPaymentTransactions(),
      ledger = emptyList(),
      settlements = emptyList(),
      stockTransfers = emptyList(),
      accounts = emptyList(),
      factoryBatches = emptyList(),
      expenses = dao.getAllExpenses(),
    )
    assertEquals(0.0, preSnap.expensesTotal, 0.001)

    // initDefaults cleans up orphaned mirror ExpenseRecordEntity, orphaned isExpenseEntity, and prunes "Ggg"
    repo.initDefaults()
    assertTrue("Orphaned mirror exp_ggg must be soft-deleted", dao.getAllExpenses().first { it.id == "exp_ggg" }.isDeleted)
    assertTrue("Orphaned expense entity ent_exp_ggg must be soft-deleted", dao.getAllPaymentEntities().first { it.id == "ent_exp_ggg" }.isDeleted)
    assertFalse("Ggg must be pruned from categories", currentCategories().any { it.equals("Ggg", ignoreCase = true) })

    // 2. Cloud categories doc pushing "Ggg" while categories_dirty=1 must STILL strip known deleted "Ggg"
    assertNotNull(dao.getKvMetaByUserKey("${SarimFirestoreSchema.COL_CATEGORIES}_dirty"))
    syncRepo.applyRemoteCategoryDoc(
      catCol = SarimFirestoreSchema.COL_CATEGORIES,
      doc = mapOf(
        SarimFirestoreSchema.COL_CATEGORIES to listOf("Operating Expense", "Ggg"),
        "${SarimFirestoreSchema.COL_CATEGORIES}_timestamp" to (now + 5_000L),
      ),
      now = now + 5_000L,
    )
    assertFalse("applyRemoteCategoryDoc must strip deleted Ggg even when categories_dirty is set", currentCategories().any { it.equals("Ggg", ignoreCase = true) })

    // 3. Remote removal of an expense transaction also hard-deletes its paired ExpenseRecordEntity & prunes category
    dao.upsertExpense(
      ExpenseRecordEntity(
        id = "exp_remote",
        name = "Tea Snacks",
        amount = 200.0,
        date = "2026-12-01",
        dateEpoch = now,
        category = "Tea Snacks",
        isDeleted = false,
        syncPending = false,
        createdAt = now,
        updatedAt = now,
      )
    )
    dao.upsertPaymentTransaction(
      PaymentTransactionEntity(
        id = "pay_remote",
        dateEpoch = now,
        type = "EXPENSE",
        entityOrExpenseName = "Tea Snacks",
        amount = 200.0,
        expenseId = "exp_remote",
        category = "Tea Snacks",
        isExpense = true,
        isDeleted = false,
        syncPending = false,
        createdAt = now,
        updatedAt = now,
      )
    )
    repo.saveCategoryIfNew(SarimFirestoreSchema.COL_CATEGORIES, "Tea Snacks")
    syncRepo.applyRemoteRecordSnapshot(
      collection = SarimFirestoreSchema.COL_TRANSACTIONS,
      docs = emptyList(),
      removedIds = listOf("pay_remote"),
      isFullPull = false,
    )
    assertNull("Remote removal of pay_remote must hard-delete pay_remote", dao.getAllPaymentTransactions().firstOrNull { it.id == "pay_remote" })
    assertNull("Remote removal of pay_remote must also hard-delete paired exp_remote", dao.getAllExpenses().firstOrNull { it.id == "exp_remote" })
    assertFalse("Tea Snacks category must be pruned after remote tx removal", currentCategories().any { it.equals("Tea Snacks", ignoreCase = true) })
  }

  private suspend fun currentCategories(): List<String> =
    JsonCodecs.decodeStrings(safeReader.getKvByUserKeyOnce(SarimFirestoreSchema.COL_CATEGORIES)?.value ?: "[]")

  private class FakeSyncRemote : SyncRemote {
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
