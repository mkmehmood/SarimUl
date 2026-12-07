package com.example

import com.example.data.local.*
import com.example.data.model.AccountSessionInfo
import com.example.data.model.SarimUuid
import com.example.data.remote.*
import com.example.data.repository.SarimRepository
import com.example.data.repository.SarimSyncAndBackupRepository
import com.example.util.SarimFormat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimPartialEditSyncTest {

  private lateinit var gateway: FakeAndroidFirebaseGateway
  private lateinit var backend: FirebaseSyncManager
  private lateinit var dao: InMemorySarimDao
  private lateinit var safeReader: SafeSqliteCacheReader
  private lateinit var uuidReg: UuidSyncRegistry
  private lateinit var repo: SarimRepository
  private lateinit var syncRepo: SarimSyncAndBackupRepository

  private val noOpLastSync = object : LastSyncStore {
    override suspend fun setLastSync(millis: Long) = Unit
  }

  @Before
  fun setUp() {
    LoginRateLimiter.recordSuccess()
    SarimUuid.clearDeviceState()
    gateway = FakeAndroidFirebaseGateway()
    backend = FirebaseSyncManager(gateway)
    dao = InMemorySarimDao()
    safeReader = SafeSqliteCacheReader(dao)
    uuidReg = UuidSyncRegistry(InMemoryKvStorePersistence())
    repo = SarimRepository(dao, safeReader, uuidReg)
    syncRepo = SarimSyncAndBackupRepository(dao, backend, noOpLastSync, safeReader, uuidReg)
  }

  @After
  fun tearDown() {
    backend.stopRealtimeListeners()
    gateway.resetAll()
    SarimUuid.clearDeviceState()
    LoginRateLimiter.recordSuccess()
  }

  private suspend fun signInAdmin(uid: String = "u_owner", email: String = "owner@sarim.test", name: String = "Owner") {
    gateway.seedAuthUser(uid, email, "Pass@1234", name, disabled = false, providerIds = listOf("password"))
    gateway.seedDoc(
      "users/$uid",
      mapOf(
        "email" to email,
        "displayName" to name,
        "roles" to listOf("admin"),
        "approved" to true,
      ),
    )
    val signIn = backend.signInWithCredentials(email, "Pass@1234")
    assertTrue("Admin sign-in failed: ${signIn.exceptionOrNull()}", signIn.isSuccess)
    val check = backend.checkUserApprovedAndLoadSession(signIn.getOrThrow(), isOnline = true)
    assertTrue("Expected Allowed admin session, got $check", check is SessionCheckResult.Allowed)
  }

  private suspend fun signInStaff(
    uid: String = "u_staff",
    email: String = "staff@sarim.test",
    name: String = "Staff Member",
    ownerUid: String = "u_owner",
    roles: List<String> = listOf("sales"),
  ): AccountSessionInfo {
    gateway.seedAuthUser(uid, email, "Pass@1234", name, disabled = false, providerIds = listOf("password"))
    gateway.seedDoc(
      "users/$uid",
      mapOf(
        "email" to email,
        "displayName" to name,
        "roles" to roles,
        "ownerUid" to ownerUid,
        "approved" to true,
      ),
    )
    val signIn = backend.signInWithCredentials(email, "Pass@1234")
    assertTrue("Staff sign-in failed: ${signIn.exceptionOrNull()}", signIn.isSuccess)
    val check = backend.checkUserApprovedAndLoadSession(signIn.getOrThrow(), isOnline = true)
    assertTrue("Expected Allowed staff session, got $check", check is SessionCheckResult.Allowed)
    return (check as SessionCheckResult.Allowed).session
  }

  @Test
  fun directCustomerEdit_updatesOnlyChangedFieldsLocallyAndInMergedCloudPatch() = runBlocking {
    signInAdmin()
    val created = repo.saveCustomer(
      editingId = null,
      name = "Khan Traders",
      phone = "03001112233",
      address = "Main Bazaar",
      oldDebit = 5000.0,
      customSalePrice = 340.0,
      ledgerPage = "P-12",
      photoUri = "",
      isRepCustomer = false,
      repName = "Direct",
    )
    val initialSync = syncRepo.syncWithFirestore()
    assertTrue("Initial sync failed: ${initialSync.exceptionOrNull()}", initialSync.isSuccess)
    val cloudPath = "users/u_owner/customers/${created.id}"
    assertEquals("Khan Traders", gateway.readDoc(cloudPath)?.get("name"))
    assertEquals(340.0, (gateway.readDoc(cloudPath)?.get("customSalePrice") as Number).toDouble(), 0.01)

    // Seed an extra cloud-only marker or unedited cloud field that must survive partial merge,
    // and attach a photo + ledger entry locally to ensure unedited side effects aren't disturbed.
    gateway.seedDoc(
      cloudPath,
      gateway.readDoc(cloudPath)!! + mapOf("address" to "Cloud Address Unchanged", "notes" to "VIP"),
    )
    dao.upsertCustomer(
      dao.getAllCustomers().first { it.id == created.id }.copy(
        photoUri = "cust:khan traders",
        syncPending = false,
      ),
    )
    dao.upsertPhoto(
      PhotoRecordEntity(
        photoKey = "cust:khan traders",
        docId = "cust:khan traders",
        data = "data:image/jpeg;base64,ABC",
        syncPending = false,
      ),
    )
    dao.clearOutbox()
    val salesBefore = dao.getAllSales().toList()

    // Edit ONLY phone
    val edited = repo.saveCustomer(
      editingId = created.id,
      name = "Khan Traders",
      phone = "03009998877",
      address = "Main Bazaar",
      oldDebit = 5000.0,
      customSalePrice = 340.0,
      ledgerPage = "P-12",
      photoUri = "cust:khan traders",
      isRepCustomer = false,
      repName = "Direct",
      actor = "Owner",
    )
    assertEquals("03009998877", edited.phone)
    assertEquals("Main Bazaar", edited.address)
    assertEquals(5000.0, edited.oldDebit, 0.01)
    assertEquals(340.0, edited.customSalePrice!!, 0.01)
    assertEquals("P-12", edited.ledgerPage)
    assertEquals("cust:khan traders", edited.photoUri)
    assertEquals(salesBefore.size, dao.getAllSales().size)

    // Outbox must hold ONLY the partial customer patch (+ partial customerPhone patch on existing OLD_DEBT sale; no photo write, no unedited fields)
    val outbox = dao.getOutboxAll()
    val custOp = outbox.single { it.collection == SarimWebSchema.COL_CUSTOMERS && it.docId == created.id }
    val patchKeys = JsonCodecs.decodeObjectPreservingNulls(custOp.payload!!).keys
    assertEquals(setOf("id", "phone", "editHistory", "updatedAt", "syncedAt"), patchKeys)
    val saleOps = outbox.filter { it.collection == SarimWebSchema.COL_SALES }
    assertEquals(1, saleOps.size)
    val salePatchKeys = JsonCodecs.decodeObjectPreservingNulls(saleOps.single().payload!!).keys
    assertEquals(setOf("id", "customerPhone", "updatedAt", "syncedAt"), salePatchKeys)

    // Sync to cloud -> phone updated, unedited cloud address/VIP notes/customSalePrice/oldDebit intact
    syncRepo.syncWithFirestore()
    assertTrue(dao.getOutboxAll().isEmpty())
    val cloudAfter = gateway.readDoc(cloudPath)!!
    assertEquals("03009998877", cloudAfter["phone"])
    assertEquals("Cloud Address Unchanged", cloudAfter["address"])
    assertEquals("VIP", cloudAfter["notes"])
    assertEquals(340.0, (cloudAfter["customSalePrice"] as Number).toDouble(), 0.01)
    assertEquals(5000.0, (cloudAfter["oldDebit"] as Number).toDouble(), 0.01)
  }

  @Test
  fun noOpCustomerAndEntityEdits_writeNothingToOutboxOrEditHistory() = runBlocking {
    val cust = repo.saveCustomer(
      editingId = null,
      name = "Noop Customer",
      phone = "03111111111",
      address = "Zone A",
      oldDebit = 100.0,
      customSalePrice = 250.0,
      ledgerPage = "L1",
      photoUri = "",
      isRepCustomer = false,
      repName = "Direct",
    )
    val ent = repo.savePaymentEntity(
      editingId = null,
      name = "Noop Entity",
      phone = "03222222222",
      wallet = "Cash",
      ledgerPage = "L2",
      openingType = "CREDIT",
      openingAmount = 1500.0,
      photoUri = "",
    )
    val syncedCust = cust.copy(syncPending = false)
    val syncedEnt = ent.copy(syncPending = false)
    dao.upsertCustomer(syncedCust)
    dao.upsertPaymentEntity(syncedEnt)
    dao.clearOutbox()

    val custRes = repo.saveCustomer(
      editingId = cust.id,
      name = "  Noop Customer ",
      phone = "03111111111",
      address = "Zone A",
      oldDebit = 100.0,
      customSalePrice = 250.0,
      ledgerPage = "L1",
      photoUri = "",
      isRepCustomer = false,
      repName = "Direct",
    )
    val entRes = repo.savePaymentEntity(
      editingId = ent.id,
      name = "Noop Entity",
      phone = "03222222222",
      wallet = "Cash",
      ledgerPage = "L2",
      openingType = "CREDIT",
      openingAmount = 1500.0,
      photoUri = "",
    )

    assertEquals(syncedCust, custRes)
    assertEquals(syncedEnt, entRes)
    assertTrue("No-op edits must not enqueue outbox writes", dao.getOutboxAll().isEmpty())
    assertTrue(JsonCodecs.decodeEditHistory(custRes.editHistoryJson).isEmpty())
    assertTrue(JsonCodecs.decodeEditHistory(entRes.editHistoryJson).isEmpty())
  }

  @Test
  fun repCustomerEdit_updatesOnlyEditedFieldsInClientsCollectionAndPreservesUneditedRateAndDebit() = runBlocking {
    signInAdmin()
    val repCust = repo.saveCustomer(
      editingId = null,
      name = "Rep Shop",
      phone = "03331234567",
      address = "Old Market",
      oldDebit = 2400.0,
      customSalePrice = 315.0,
      ledgerPage = "R-04",
      photoUri = "",
      isRepCustomer = true,
      repName = "Farman",
      locationConfirmed = true,
    )
    syncRepo.syncWithFirestore()
    val cloudPath = "users/u_owner/clients/${repCust.id}"
    assertEquals(315.0, (gateway.readDoc(cloudPath)?.get("customSalePrice") as Number).toDouble(), 0.01)

    dao.upsertCustomer(dao.getAllCustomers().first { it.id == repCust.id }.copy(syncPending = false))
    dao.clearOutbox()

    // 1. Edit only ledgerPage -> locationConfirmed remains true and is omitted from patch
    val ledgerEdited = repo.saveCustomer(
      editingId = repCust.id,
      name = "Rep Shop",
      phone = "03331234567",
      address = "Old Market",
      oldDebit = 2400.0,
      customSalePrice = 315.0,
      ledgerPage = "R-08",
      photoUri = "",
      isRepCustomer = true,
      repName = "Farman",
    )
    assertEquals("R-08", ledgerEdited.ledgerPage)
    assertEquals(315.0, ledgerEdited.customSalePrice!!, 0.01)
    assertTrue(ledgerEdited.locationConfirmed)

    val outboxLedger = dao.getOutboxAll()
    assertEquals(1, outboxLedger.size)
    assertEquals(SarimWebSchema.COL_CLIENTS, outboxLedger.single().collection)
    assertEquals(
      setOf("id", "ledgerPage", "editHistory", "updatedAt", "syncedAt"),
      JsonCodecs.decodeObjectPreservingNulls(outboxLedger.single().payload!!).keys,
    )

    syncRepo.syncWithFirestore()
    dao.upsertCustomer(dao.getAllCustomers().first { it.id == repCust.id }.copy(syncPending = false))
    dao.clearOutbox()

    // 2. Edit ledgerPage and manual address -> locationConfirmed resets false and only those changed fields are patched
    val edited = repo.saveCustomer(
      editingId = repCust.id,
      name = "Rep Shop",
      phone = "03331234567",
      address = "New Plaza",
      oldDebit = 2400.0,
      customSalePrice = 315.0,
      ledgerPage = "R-09",
      photoUri = "",
      isRepCustomer = true,
      repName = "Farman",
    )
    assertEquals("New Plaza", edited.address)
    assertEquals("R-09", edited.ledgerPage)
    assertEquals(315.0, edited.customSalePrice!!, 0.01)
    assertFalse(edited.locationConfirmed)

    val outbox = dao.getOutboxAll()
    assertEquals(1, outbox.size)
    assertEquals(SarimWebSchema.COL_CLIENTS, outbox.single().collection)
    val patchKeys = JsonCodecs.decodeObjectPreservingNulls(outbox.single().payload!!).keys
    assertEquals(setOf("id", "address", "ledgerPage", "locationConfirmed", "editHistory", "updatedAt", "syncedAt"), patchKeys)

    syncRepo.syncWithFirestore()
    val cloudAfter = gateway.readDoc(cloudPath)!!
    assertEquals("New Plaza", cloudAfter["address"])
    assertEquals("R-09", cloudAfter["ledgerPage"])
    assertEquals(315.0, (cloudAfter["customSalePrice"] as Number).toDouble(), 0.01)
    assertEquals("Farman", cloudAfter["salesRep"])
    assertEquals("03331234567", cloudAfter["phone"])
  }

  @Test
  fun entityPartialEdits_syncOnlyEditedFieldsAndRecomputeBalanceOnlyWhenOpeningChanges() = runBlocking {
    signInAdmin()
    val ent = repo.savePaymentEntity(
      editingId = null,
      name = "UBL Meezan Account",
      phone = "03450001122",
      wallet = "UBL Bank",
      ledgerPage = "E-1",
      openingType = "CREDIT",
      openingAmount = 10_000.0,
      photoUri = "",
      address = "Bank Road",
      category = "Bank",
      notes = "Primary",
    )
    // Add a transaction so currentBalance = 10,000 + 2,500 = 12,500
    val today = SarimFormat.startOfDay(System.currentTimeMillis())
    repo.savePaymentTransaction(
      editingId = null,
      dateEpoch = today,
      type = "PAYMENT_IN",
      name = ent.name,
      amount = 2500.0,
      description = "Deposit",
      photoUri = "",
      addToLedger = false,
      entityId = ent.id,
    )
    syncRepo.syncWithFirestore()
    val entCloudPath = "users/u_owner/entities/${ent.id}"
    assertEquals(12_500.0, (gateway.readDoc(entCloudPath)?.get("currentBalance") as Number).toDouble(), 0.01)
    dao.clearOutbox()

    // 1. Edit ONLY wallet
    val walletEdited = repo.savePaymentEntity(
      editingId = ent.id,
      name = ent.name,
      phone = ent.phone,
      wallet = "Meezan Bank",
      ledgerPage = ent.ledgerPage,
      openingType = "CREDIT",
      openingAmount = 10_000.0,
      photoUri = "",
    )
    assertEquals("Meezan Bank", walletEdited.wallet)
    assertEquals("Bank Road", walletEdited.address)
    assertEquals("Bank", walletEdited.category)
    assertEquals("Primary", walletEdited.notes)
    assertEquals(12_500.0, walletEdited.currentBalance, 0.01)

    val outboxWallet = dao.getOutboxAll()
    assertEquals(1, outboxWallet.size)
    val walletPatchKeys = JsonCodecs.decodeObjectPreservingNulls(outboxWallet.single().payload!!).keys
    assertEquals(setOf("id", "wallet", "editHistory", "updatedAt", "syncedAt"), walletPatchKeys)

    syncRepo.syncWithFirestore()
    assertEquals("Meezan Bank", gateway.readDoc(entCloudPath)!!["wallet"])
    assertEquals("Bank Road", gateway.readDoc(entCloudPath)!!["address"])
    assertEquals(12_500.0, (gateway.readDoc(entCloudPath)!!["currentBalance"] as Number).toDouble(), 0.01)

    // 2. Edit ONLY openingAmount -> shifts currentBalance by delta (+2,000 -> 14,500) & omits phone/wallet/name
    dao.clearOutbox()
    val openingEdited = repo.savePaymentEntity(
      editingId = ent.id,
      name = ent.name,
      phone = ent.phone,
      wallet = "Meezan Bank",
      ledgerPage = ent.ledgerPage,
      openingType = "CREDIT",
      openingAmount = 12_000.0,
      photoUri = "",
    )
    assertEquals(14_500.0, openingEdited.currentBalance, 0.01)
    assertEquals(12_000.0, openingEdited.openingAmount, 0.01)
    val outboxOpen = dao.getOutboxAll()
    assertEquals(1, outboxOpen.size)
    val openPatchKeys = JsonCodecs.decodeObjectPreservingNulls(outboxOpen.single().payload!!).keys
    assertEquals(setOf("id", "openingBalance", "currentBalance", "editHistory", "updatedAt", "syncedAt"), openPatchKeys)
  }

  @Test
  fun consecutiveOfflinePartialEdits_mergeCumulativelyInOutboxWithoutLosingEarlierChanges() = runBlocking {
    val ent = repo.savePaymentEntity(
      editingId = null,
      name = "Offline Vendor",
      phone = "03000000001",
      wallet = "Cash",
      ledgerPage = "10",
      openingType = "CREDIT",
      openingAmount = 500.0,
      photoUri = "",
    )
    // Simulate already synced baseline, then two offline partial edits back-to-back
    dao.upsertPaymentEntity(ent.copy(syncPending = false))
    dao.clearOutbox()

    repo.savePaymentEntity(
      editingId = ent.id,
      name = "Offline Vendor",
      phone = "03000000099",
      wallet = "Cash",
      ledgerPage = "10",
      openingType = "CREDIT",
      openingAmount = 500.0,
      photoUri = "",
    )
    repo.savePaymentEntity(
      editingId = ent.id,
      name = "Offline Vendor",
      phone = "03000000099",
      wallet = "JazzCash",
      ledgerPage = "10",
      openingType = "CREDIT",
      openingAmount = 500.0,
      photoUri = "",
    )

    val outbox = dao.getOutboxAll().filter { it.collection == SarimWebSchema.COL_ENTITIES && it.docId == ent.id }
    assertEquals(1, outbox.size)
    val mergedPatch = JsonCodecs.decodeObjectPreservingNulls(outbox.single().payload!!)
    assertEquals("03000000099", mergedPatch["phone"])
    assertEquals("JazzCash", mergedPatch["wallet"])
    assertFalse("Unedited name must not be in partial patch", mergedPatch.containsKey("name"))
  }

  @Test
  fun gatedMemberPartialEdit_andAdminApproval_mergeIntoCloudAndAdminLocalRoomWithoutWipingFields() = runBlocking {
    // 1. Seed existing cloud customer + entity in owner's workspace
    val cust = CustomerEntity(
      id = "cust-gate-1",
      name = "Alpha Mart",
      phone = "03001110000",
      address = "Original Street",
      oldDebit = 7500.0,
      customSalePrice = 350.0,
      ledgerPage = "P-5",
      photoUri = "cust:alpha mart",
      updatedAt = 1_750_000_000_000L,
    )
    val ent = PaymentEntityRecord(
      id = "ent-gate-1",
      name = "Cash Box",
      phone = "03121112222",
      wallet = "Old Wallet",
      ledgerPage = "E-3",
      openingAmount = 4000.0,
      currentBalance = 6200.0,
      type = "payee",
      photoUri = "entity:ent-gate-1",
      address = "Suite 1",
      category = "Cash",
      notes = "Desk drawer",
      updatedAt = 1_750_000_000_000L,
    )
    gateway.seedDoc("users/u_owner/customers/${cust.id}", SarimWebSchema.customerToMap(cust))
    gateway.seedDoc("users/u_owner/entities/${ent.id}", SarimWebSchema.entityToMap(ent))

    // 2. Member edits ONLY phone on customer and wallet on entity while gated
    val staffSession = signInStaff()
    dao.upsertCustomer(cust)
    dao.upsertPaymentEntity(ent)
    repo.saveCustomer(
      editingId = cust.id,
      name = cust.name,
      phone = "03007778888",
      address = cust.address,
      oldDebit = cust.oldDebit,
      customSalePrice = cust.customSalePrice,
      ledgerPage = cust.ledgerPage,
      photoUri = cust.photoUri,
      isRepCustomer = false,
      repName = "Direct",
      actor = staffSession.name,
    )
    repo.savePaymentEntity(
      editingId = ent.id,
      name = ent.name,
      phone = ent.phone,
      wallet = "New Bank Wallet",
      ledgerPage = ent.ledgerPage,
      openingType = "CREDIT",
      openingAmount = 4000.0,
      photoUri = ent.photoUri,
      actor = staffSession.name,
    )
    val pendingSync = syncRepo.syncWithFirestore(isGated = true, session = staffSession)
    assertTrue("Gated sync failed: ${pendingSync.exceptionOrNull()}", pendingSync.isSuccess)

    val pendingDocs = gateway.listDocsMap("users/u_owner/pending")
    assertEquals(2, pendingDocs.size)
    val custPendingDoc = pendingDocs["customers__${cust.id}"]!!
    @Suppress("UNCHECKED_CAST")
    val custPendingData = custPendingDoc["data"] as Map<String, Any?>
    assertEquals("03007778888", custPendingData["phone"])
    assertFalse("Pending customer patch should not resend address", custPendingData.containsKey("address"))

    // 3. Admin signs in, loads pending docs into a fresh Admin DAO holding existing local records & photos, and approves
    signInAdmin()
    val adminDao = InMemorySarimDao()
    adminDao.upsertCustomer(cust)
    adminDao.upsertPaymentEntity(ent)
    val adminSafeReader = SafeSqliteCacheReader(adminDao)
    val adminSync = SarimSyncAndBackupRepository(
      adminDao,
      backend,
      noOpLastSync,
      adminSafeReader,
      UuidSyncRegistry(InMemoryKvStorePersistence()),
    )
    val approvals = pendingDocs.entries.mapNotNull { (pid, doc) -> SarimWebPullMappers.mapToApproval(pid, doc) }
    val res = adminSync.resolveApprovals(approvals, approved = true, deciderUid = "u_owner", deciderName = "Owner")
    assertTrue("Admin approval failed: ${res.exceptionOrNull()}", res.isSuccess)

    // Verify cloud merged cleanly
    val cloudCust = gateway.readDoc("users/u_owner/customers/${cust.id}")!!
    assertEquals("03007778888", cloudCust["phone"])
    assertEquals("Original Street", cloudCust["address"])
    assertEquals(350.0, (cloudCust["customSalePrice"] as Number).toDouble(), 0.01)
    assertEquals(7500.0, (cloudCust["oldDebit"] as Number).toDouble(), 0.01)

    val cloudEnt = gateway.readDoc("users/u_owner/entities/${ent.id}")!!
    assertEquals("New Bank Wallet", cloudEnt["wallet"])
    assertEquals(6200.0, (cloudEnt["currentBalance"] as Number).toDouble(), 0.01)
    assertEquals("Suite 1", cloudEnt["address"])
    assertEquals("Desk drawer", cloudEnt["notes"])

    // Verify Admin's local Room merged only approved patch fields & preserved photoUri + unedited fields
    val localCust = adminDao.getAllCustomers().first { it.id == cust.id }
    assertEquals("03007778888", localCust.phone)
    assertEquals("Original Street", localCust.address)
    assertEquals(350.0, localCust.customSalePrice!!, 0.01)
    assertEquals("cust:alpha mart", localCust.photoUri)

    val localEnt = adminDao.getAllPaymentEntities().first { it.id == ent.id }
    assertEquals("New Bank Wallet", localEnt.wallet)
    assertEquals(6200.0, localEnt.currentBalance, 0.01)
    assertEquals("entity:ent-gate-1", localEnt.photoUri)
  }

  @Test
  fun remotePullAndPhotosSnapshot_preservePhotoUriWithoutMarkingSyncPending() = runBlocking {
    val ent = PaymentEntityRecord(
      id = "ent-photo-1",
      name = "Photo Entity",
      photoUri = "entity:ent-photo-1",
      updatedAt = 1000L,
      syncPending = false,
    )
    dao.upsertPaymentEntity(ent)

    // Remote entity doc arrives with newer updatedAt & edited wallet (without photoUri field, per Firestore schema)
    val remoteEntityMap = SarimWebSchema.entityToMap(
      ent.copy(wallet = "Remote Wallet", updatedAt = 2000L),
    )
    syncRepo.applyRemoteRecordSnapshot(
      collection = SarimWebSchema.COL_ENTITIES,
      docs = listOf(ent.id to remoteEntityMap.filterValues { it != null }.mapValues { it.value!! }),
      removedIds = emptyList(),
    )
    val pulled = dao.getAllPaymentEntities().first { it.id == ent.id }
    assertEquals("Remote Wallet", pulled.wallet)
    assertEquals("entity:ent-photo-1", pulled.photoUri)
    assertFalse(pulled.syncPending)

    // Photos snapshot hydrates entity.photoUri cleanly and keeps syncPending = false
    dao.upsertPaymentEntity(pulled.copy(photoUri = "", syncPending = false))
    syncRepo.applyRemotePhotosSnapshot(
      upserts = listOf(
        "entity:${ent.id}" to mapOf(
          "key" to "entity:${ent.id}",
          "data" to "data:image/jpeg;base64,XYZ",
          "deleted" to false,
          "updatedAt" to 3000L,
        ),
      ),
    )
    val hydrated = dao.getAllPaymentEntities().first { it.id == ent.id }
    assertEquals("entity:${ent.id}", hydrated.photoUri)
    assertFalse(hydrated.syncPending)
  }
}
