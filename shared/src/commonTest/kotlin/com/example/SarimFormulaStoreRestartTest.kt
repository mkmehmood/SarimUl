package com.example

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import com.example.platform.epochMillis
import com.example.data.local.*
import com.example.data.model.FormulaIngredient
import com.example.data.remote.*
import com.example.data.repository.*
import com.example.data.repository.summary.*
import com.example.data.local.codec.*
import com.example.data.local.prefs.*
import com.example.data.remote.firestore.*
import com.example.data.remote.sync.*
class SarimFormulaStoreRestartTest {

  private lateinit var dao: InMemorySarimDao
  private lateinit var safeReader: SafeSqliteCacheReader
  private lateinit var uuidReg: UuidSyncRegistry
  private lateinit var repo: SarimRepository
  private lateinit var remote: TestFirestoreRemote
  private lateinit var syncRepo: SarimSyncAndBackupRepository

  @BeforeTest
  fun setUp() {
    dao = InMemorySarimDao()
    safeReader = SafeSqliteCacheReader(dao)
    uuidReg = UuidSyncRegistry(InMemoryKvStorePersistence())
    repo = SarimRepository(dao, safeReader, uuidReg)
    remote = TestFirestoreRemote()
    val lastSync = object : LastSyncStore {
      override suspend fun setLastSync(millis: Long) {}
    }
    syncRepo = SarimSyncAndBackupRepository(dao, remote, lastSync, safeReader, uuidReg)
  }

  @Test
  fun restartWithOlderCloudFormulasAndCustomIds_preservesIngredients_noDuplicates_andHealsStores() = runBlocking {
    val cloudTs = 1_700_000_000_000L // Much older than epochMillis()
    val mat = RawMaterialEntity(
      id = "mat_flour",
      name = "FLOUR",
      unitName = "bag",
      conversionFactorKg = 50.0,
      stockKg = 500.0,
      avgCostPerKg = 120.0,
      // Opening stock with no purchase lot: only untracked materials keep a stored stock after reconcile.
      purchasesTracked = false,
      syncPending = false,
      createdAt = cloudTs,
      updatedAt = cloudTs,
    )
    remote.collections[SarimFirestoreSchema.COL_INVENTORY] = linkedMapOf(
      mat.id to SarimFirestoreSchema.materialToMap(mat).toMutableMap()
    )

    val cloudStandard = FormulaEntity(
      id = "frm-cloud-standard",
      name = "STANDARD",
      additionalCostPerUnit = 750.0,
      costAdjustmentFactor = 1.0,
      ingredientsJson = JsonCodecs.encodeIngredients(
        listOf(FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 25.0))
      ),
      unitsAvailable = 4.0,
      unitsUsed = 0.0,
      syncPending = false,
      createdAt = cloudTs,
      updatedAt = cloudTs,
    )
    val cloudAsaan = FormulaEntity(
      id = "frm-cloud-asaan",
      name = "ASAAN",
      additionalCostPerUnit = 500.0,
      costAdjustmentFactor = 1.0,
      ingredientsJson = JsonCodecs.encodeIngredients(
        listOf(FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 20.0))
      ),
      syncPending = false,
      createdAt = cloudTs,
      updatedAt = cloudTs,
    )
    remote.singletons["${SarimFirestoreSchema.COL_FORMULAS}/config"] = SarimFirestoreSchema.formulasConfigDocPayload(
      formulas = listOf(cloudStandard, cloudAsaan),
      savedCalcs = emptyList(),
      materials = mapOf(mat.id to mat),
      ts = cloudTs,
    ).toMutableMap()

    val cloudStores = listOf(
      StoreEntity(storeKey = "zubair", name = "ZUBAIR", formulaId = cloudStandard.id, salePricePerKg = 400.0, syncPending = false, updatedAt = cloudTs),
      StoreEntity(storeKey = "mahmood", name = "MAHMOOD", formulaId = cloudStandard.id, salePricePerKg = 400.0, syncPending = false, updatedAt = cloudTs),
      StoreEntity(storeKey = "asaan", name = "ASAAN", formulaId = cloudAsaan.id, salePricePerKg = 380.0, syncPending = false, updatedAt = cloudTs),
    )
    remote.singletons["${SarimFirestoreSchema.COL_STORES}/list"] =
      SarimFirestoreSchema.storesListDocPayload(cloudStores, cloudTs).toMutableMap()

    // Simulate device restart initialization before cloud sync completes
    SarimSeedHelper.ensureStructuralDefaults(dao)
    FormulaUnitsReconciler.reconcile(dao)

    // Sync after restart
    val syncRes = syncRepo.syncWithFirestore(isGated = false, session = null)
    assertTrue(syncRes.isSuccess, "Sync failed: ${syncRes.exceptionOrNull()}")

    val activeFormulas = dao.getAllFormulas().filter { !it.isDeleted }
    assertEquals(2, activeFormulas.size, "No duplicate STANDARD or ASAAN should exist")
    assertEquals(setOf("frm-cloud-standard", "frm-cloud-asaan"), activeFormulas.map { it.id }.toSet())

    val pulledStandard = activeFormulas.first { it.id == "frm-cloud-standard" }
    val pulledIngs = JsonCodecs.decodeIngredients(pulledStandard.ingredientsJson)
    assertEquals(1, pulledIngs.size)
    assertEquals(25.0, pulledIngs.first().qtyKg, 1e-6)

    // Stores must point to the configured cloud formulas, not orphaned formula_standard
    val storesByKey = dao.getAllStores().filter { !it.isDeleted }.associateBy { it.storeKey }
    assertEquals("frm-cloud-standard", storesByKey.getValue("zubair").formulaId)
    assertEquals("frm-cloud-standard", storesByKey.getValue("mahmood").formulaId)
    assertEquals("frm-cloud-asaan", storesByKey.getValue("asaan").formulaId)

    // Cloud singleton must NOT have been overwritten with empty seeds
    @Suppress("UNCHECKED_CAST")
    val remoteFormulasAfter = remote.singletons["${SarimFirestoreSchema.COL_FORMULAS}/config"]?.get("formulas") as List<Map<String, Any?>>
    assertEquals(2, remoteFormulasAfter.size)
    assertFalse((remoteFormulasAfter.first()["ingredients"] as List<*>).isEmpty())

    // Updating store in Store Manager and producing new units in Factory works immediately after restart
    repo.saveStore("ZUBAIR", "frm-cloud-asaan", null, editingKey = "zubair")
    assertEquals("frm-cloud-asaan", dao.getAllStores().first { it.storeKey == "zubair" }.formulaId)

    repo.saveFactoryBatch(epochMillis() - 60_000L, pulledStandard, units = 2.0)
    assertEquals(1, dao.getAllFactoryBatches().count { !it.isDeleted && it.formulaId == pulledStandard.id })
  }

  @Test
  fun formulaUnitsReconciler_updatesCachedCountsLocallyWithoutMarkingSyncPending() = runBlocking {
    val origUpdatedAt = 1_710_000_000_000L
    val mat = RawMaterialEntity(id = "m1", name = "SUGAR", stockKg = 100.0, avgCostPerKg = 100.0, syncPending = false)
    dao.upsertRawMaterial(mat)
    val formula = FormulaEntity(
      id = "f1",
      name = "STANDARD",
      ingredientsJson = JsonCodecs.encodeIngredients(
        listOf(FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 10.0))
      ),
      unitsAvailable = 99.0, // Stale cache number vs local batches
      unitsUsed = 0.0,
      syncPending = false,
      createdAt = origUpdatedAt,
      updatedAt = origUpdatedAt,
    )
    dao.upsertFormula(formula)
    dao.upsertFactoryBatch(
      FactoryBatchEntity(
        id = "fb1",
        dateEpoch = origUpdatedAt,
        formulaId = "f1",
        formulaName = "STANDARD",
        unitsProduced = 5.0,
        rawUsedKg = 50.0,
        outputKg = 50.0,
        materialsCost = 5000.0,
        additionalCost = 0.0,
        totalCost = 5000.0,
        costPerUnit = 1000.0,
        syncPending = false,
        updatedAt = origUpdatedAt,
      )
    )

    val changed = FormulaUnitsReconciler.reconcile(dao, now = origUpdatedAt + 999_999L)
    assertEquals(1, changed)

    val updated = dao.getAllFormulas().first { it.id == "f1" }
    assertEquals(5.0, updated.unitsAvailable, 1e-9)
    assertFalse(updated.syncPending, "Reconcile must not mark formula syncPending")
    assertEquals(origUpdatedAt, updated.updatedAt, "Reconcile must preserve original updatedAt")
    assertNull(dao.getKvMetaByUserKey("formulas_timestamp"), "Reconcile must not touch formulas_timestamp")
  }

  @Test
  fun deduplicateAllData_keepsConfiguredFormulaOverNewerEmptyDuplicateAndMigratesStoreLink() = runBlocking {
    val configuredTs = 1_700_000_000_000L
    val emptySeedTs = 1_800_000_000_000L
    val configured = FormulaEntity(
      id = "frm-real",
      name = "STANDARD",
      ingredientsJson = JsonCodecs.encodeIngredients(
        listOf(FormulaIngredient(refType = "MATERIAL", refId = "m1", refName = "CHORA", qtyKg = 15.0))
      ),
      updatedAt = configuredTs,
      syncPending = false,
    )
    val emptyDup = FormulaEntity(
      id = "formula_standard",
      name = "STANDARD",
      ingredientsJson = "[]",
      updatedAt = emptySeedTs, // Higher timestamp than configured!
      syncPending = false,
    )
    dao.upsertFormula(configured)
    dao.upsertFormula(emptyDup)
    dao.upsertStore(
      StoreEntity(storeKey = "zubair", name = "ZUBAIR", formulaId = emptyDup.id, salePricePerKg = 400.0, syncPending = false, updatedAt = emptySeedTs)
    )

    val removed = syncRepo.deduplicateAllData()
    assertEquals(1, removed)

    val active = dao.getAllFormulas().filter { !it.isDeleted }
    assertEquals(listOf("frm-real"), active.map { it.id })
    assertEquals("frm-real", dao.getAllStores().first { it.storeKey == "zubair" }.formulaId)
  }

  @Test
  fun mapFormulasConfigDoc_decodesDefaultsFallbackAndPrefixedSubFormulas() {
    val doc = linkedMapOf<String, Any>(
      "formulas_timestamp" to 1_720_000_000_000L,
      "formulas" to listOf(
        mapOf(
          "id" to "frm-child",
          "name" to "BASE",
          "ingredients" to emptyList<Any>(),
        ),
        mapOf(
          "id" to "frm-parent",
          "name" to "PREMIUM",
          "ingredients" to listOf(
            mapOf("id" to "formula:frm-child", "kind" to "formula", "name" to "BASE", "quantity" to 5.0),
          ),
        ),
      ),
      "defaults" to mapOf(
        "frm-child" to listOf(
          mapOf("id" to "mat_chora", "name" to "CHORA", "quantity" to 10.0),
        ),
      ),
    )

    val (mapped, _) = SarimFirestorePullMappers.mapFormulasConfigDoc(doc, emptyMap())
    val child = mapped.first { it.id == "frm-child" }
    val parent = mapped.first { it.id == "frm-parent" }

    val childIngs = JsonCodecs.decodeIngredients(child.ingredientsJson)
    assertEquals(1, childIngs.size)
    assertEquals("mat_chora", childIngs.first().refId)

    val parentIngs = JsonCodecs.decodeIngredients(parent.ingredientsJson)
    assertEquals(1, parentIngs.size)
    assertEquals("FORMULA", parentIngs.first().refType)
    assertEquals("frm-child", parentIngs.first().refId)
  }

  private class TestFirestoreRemote : SyncRemote {
    val collections = linkedMapOf<String, MutableMap<String, MutableMap<String, Any?>>>()
    val singletons = linkedMapOf<String, MutableMap<String, Any?>>()
    private val user = object : SyncUser {
      override val uid: String = "admin_1"
      override val displayName: String = "Admin"
      override val email: String = "admin@sarim.test"
    }

    override fun currentSyncUser(): SyncUser = user
    override suspend fun resolveWorkspaceRootUid(): String = user.uid

    override suspend fun pushCollectionBatch(
      collectionName: String,
      docs: List<Pair<String, Map<String, Any?>>>,
    ): Result<Int> {
      val col = collections.getOrPut(collectionName) { linkedMapOf() }
      docs.forEach { (id, m) -> col[id] = m.toMutableMap() }
      return Result.success(docs.size)
    }

    override suspend fun pushSingletonDoc(collectionName: String, docId: String, data: Map<String, Any?>): Result<Unit> {
      singletons["$collectionName/$docId"] = data.toMutableMap()
      return Result.success(Unit)
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun fetchSingletonDoc(collectionName: String, docId: String): Result<Map<String, Any>?> =
      Result.success(singletons["$collectionName/$docId"]?.filterValues { it != null } as? Map<String, Any>)

    @Suppress("UNCHECKED_CAST")
    override suspend fun fetchCollectionDocs(collectionName: String): Result<List<Pair<String, Map<String, Any>>>> =
      Result.success(
        collections[collectionName].orEmpty().map { (id, m) -> id to (m.filterValues { it != null } as Map<String, Any>) }
      )

    @Suppress("UNCHECKED_CAST")
    override suspend fun fetchSingleCloudDoc(collection: String, docId: String): Result<Map<String, Any>?> =
      Result.success(collections[collection]?.get(docId)?.filterValues { it != null } as? Map<String, Any>)

    override suspend fun commitCollectionChanges(
      collection: String,
      deleteIds: List<String>,
      writes: List<Map<String, Any?>>,
    ): Result<Int> = Result.success(deleteIds.size + writes.size)

    override suspend fun pushDeletionTombstones(tombstones: List<DeletionTombstoneEntity>): Result<Int> =
      Result.success(tombstones.size)

    override suspend fun purgeDeletionTombstones(): Result<Int> = Result.success(0)
    override suspend fun emitSyncUpdate(collections: Collection<String>) {}
    override suspend fun submitPendingBatch(
      items: List<PendingSubmitItem>,
      whoUid: String,
      whoName: String,
      whoEmail: String,
    ): Result<Int> = Result.success(items.size)

    override suspend fun loadWorkspaceAccounts(wsUid: String): Result<List<AppAccountEntity>> =
      Result.success(emptyList())

    override suspend fun fetchOwnPendingDocs(selfUid: String): Result<List<Pair<String, Map<String, Any>>>> =
      Result.success(emptyList())

    override suspend fun drainOutboxOp(
      op: NdappOutboxEntity,
      isGated: Boolean,
      whoUid: String,
      whoName: String,
      whoEmail: String,
      isEdit: Boolean,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun discardApprovalsBatch(
      items: List<ApprovalRequestEntity>,
      deciderUid: String,
      deciderName: String,
    ): Result<Int> = Result.success(items.size)

    override suspend fun commitApprovalsBatch(
      items: List<ApprovalRequestEntity>,
      deciderUid: String,
      deciderName: String,
    ): Result<Int> = Result.success(items.size)

    override suspend fun deleteOwnPendingDoc(pendingId: String) {}
  }
}
