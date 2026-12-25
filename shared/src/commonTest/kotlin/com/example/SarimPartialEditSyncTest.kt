package com.example

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import com.example.platform.epochMillis
import com.example.data.local.*
import com.example.data.remote.sync.InMemoryKvStorePersistence
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.data.remote.sync.UuidSyncRegistry
import com.example.data.repository.PatchOverlay
import com.example.data.repository.SarimRepository
import com.example.data.local.codec.*
/** Edits queue and apply PATCHES: only the fields that changed travel, and a patch can never blank the rest of a row. */
class SarimPartialEditSyncTest {
  private lateinit var dao: InMemorySarimDao
  private lateinit var reader: SafeSqliteCacheReader
  private lateinit var repo: SarimRepository

  @BeforeTest
  fun setUp() {
    dao = InMemorySarimDao()
    reader = SafeSqliteCacheReader(dao)
    repo = SarimRepository(dao, reader, UuidSyncRegistry(InMemoryKvStorePersistence()))
  }

  private suspend fun settle(collection: String, id: String) {
    // As after a successful upload: nothing queued, and the row is no longer pending.
    reader.getOutboxAllOnce().filter { it.collection == collection && it.docId == id }.forEach { dao.removeOutbox(it.id) }
    dao.getAllCustomers().firstOrNull { it.id == id }?.let { dao.upsertCustomer(it.copy(syncPending = false)) }
    dao.getAllPaymentEntities().firstOrNull { it.id == id }?.let { dao.upsertPaymentEntity(it.copy(syncPending = false)) }
  }

  private suspend fun queued(collection: String, id: String): Map<String, Any?> {
    val op = reader.getOutboxAllOnce().last { it.collection == collection && it.docId == id }
    return JsonCodecs.decodeObjectPreservingNulls(op.payload.orEmpty())
  }

  @Test
  fun customerEdit_syncsOnlyTheEditedField() = runBlocking {
    val c = repo.saveCustomer(null, "Ali", "0300", "Lahore", 0.0, null, "", "", false, "")
    settle(SarimFirestoreSchema.COL_CUSTOMERS, c.id)
    repo.saveCustomer(c.id, "Ali", "0311", "Lahore", 0.0, null, "", "", false, "")
    val patch = queued(SarimFirestoreSchema.COL_CUSTOMERS, c.id)
    assertEquals("0311", patch["phone"])
    assertTrue(patch.containsKey("updatedAt"))
    for (untouched in listOf("name", "address", "oldDebit", "currentCredit", "customSalePrice", "ledgerPage")) {
      assertFalse(patch.containsKey(untouched), "$untouched must not be re-sent")
    }
  }

  @Test
  fun editingNothing_changesNothingAndQueuesNothing() = runBlocking {
    val c = repo.saveCustomer(null, "Ali", "0300", "Lahore", 0.0, null, "", "", false, "")
    settle(SarimFirestoreSchema.COL_CUSTOMERS, c.id)
    val same = repo.saveCustomer(c.id, "Ali", "0300", "Lahore", 0.0, null, "", "", false, "")
    assertEquals(c.updatedAt, same.updatedAt)
    assertTrue(reader.getOutboxAllOnce().none { it.collection == SarimFirestoreSchema.COL_CUSTOMERS && it.docId == c.id })
  }

  @Test
  fun editOfARecordThatNeverUploaded_sendsTheWholeDocumentNotAHalfEmptyPatch() = runBlocking {
    val c = repo.saveCustomer(null, "Ali", "0300", "Lahore", 0.0, null, "", "", false, "")
    // The first upload never happened and nothing is queued for it any more (e.g. it was dropped after retries).
    reader.getOutboxAllOnce().filter { it.docId == c.id }.forEach { dao.removeOutbox(it.id) }
    repo.saveCustomer(c.id, "Ali", "0311", "Lahore", 0.0, null, "", "", false, "")
    val doc = queued(SarimFirestoreSchema.COL_CUSTOMERS, c.id)
    assertEquals("0311", doc["phone"])
    assertEquals("Ali", doc["name"]) // full document: the unedited fields are there too
    assertEquals("Lahore", doc["address"])
  }

  @Test
  fun editBeforeTheFirstUploadFinishes_keepsTheCreationFieldsAndTheEdit() = runBlocking {
    val c = repo.saveCustomer(null, "Ali", "0300", "Lahore", 0.0, null, "", "", false, "")
    repo.saveCustomer(c.id, "Ali", "0311", "Lahore", 0.0, null, "", "", false, "")
    val doc = queued(SarimFirestoreSchema.COL_CUSTOMERS, c.id)
    assertEquals("Ali", doc["name"])
    assertEquals("0311", doc["phone"])
  }

  @Test
  fun entityEdit_syncsOnlyTheEditedField() = runBlocking {
    repo.savePaymentEntity(null, "Landlord", "0300", "", "", "CREDIT", 0.0, "", "")
    val e = dao.getAllPaymentEntities().first { it.name.equals("Landlord", true) }
    settle(SarimFirestoreSchema.COL_ENTITIES, e.id)
    repo.savePaymentEntity(e.id, "Landlord", "0322", "", "", "CREDIT", 0.0, "", "")
    val patch = queued(SarimFirestoreSchema.COL_ENTITIES, e.id)
    assertEquals("0322", patch["phone"])
    assertFalse(patch.containsKey("name"))
    assertFalse(patch.containsKey("openingBalance"))
  }

  @Test
  fun renamePatch_laidOverALocalTransaction_keepsItsAmount() = runBlocking {
    val now = epochMillis()
    repo.saveRawMaterialPurchase("Lime", now, "bag", 10.0, 50.0, 1000.0, "NEW", null, "Supplier S", "")
    val sup = dao.getAllPaymentEntities().first { !it.isDeleted && it.name == "Supplier S" }
    val tx = repo.savePaymentTransaction(null, now, "PAYMENT_IN", sup.name, 5000.0, "Invoice", "", false, entityId = sup.id)
    val patch = linkedMapOf<String, Any?>("id" to tx.id, "entityName" to "RENAMED", "updatedAt" to now)
    assertTrue(PatchOverlay.isPartial(SarimFirestoreSchema.COL_TRANSACTIONS, patch))
    val resolved = PatchOverlay.resolve(dao, SarimFirestoreSchema.COL_TRANSACTIONS, tx.id, patch)!!
    val applied = SarimFirestoreSchema.mapToTransaction(tx.id, resolved)!!
    assertEquals("RENAMED", applied.entityOrExpenseName)
    assertEquals(tx.amount, applied.amount, 0.001) // a bare patch would have rebuilt this row with amount 0
    assertNull(PatchOverlay.resolve(dao, SarimFirestoreSchema.COL_TRANSACTIONS, "no-such-row", patch)) // nothing to land on
    val full = SarimFirestoreSchema.transactionToMap(tx)
    assertSame(full, PatchOverlay.resolve(dao, SarimFirestoreSchema.COL_TRANSACTIONS, tx.id, full)) // full documents pass through
  }
}
