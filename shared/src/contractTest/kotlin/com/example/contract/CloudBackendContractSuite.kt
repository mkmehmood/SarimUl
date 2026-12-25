package com.example.contract

import com.example.data.local.AppAccountEntity
import com.example.data.local.ApprovalRequestEntity
import com.example.data.local.CustomerEntity
import com.example.data.local.DeletionTombstoneEntity
import com.example.data.local.prefs.LastSyncStore
import com.example.data.local.NdappOutboxEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.local.SarimDao
import com.example.data.model.AccountSessionInfo
import com.example.data.model.SarimUuid
import com.example.data.remote.sync.AdminAccountPrepareResult
import com.example.data.remote.sync.AdminPasswordUpdateResult
import com.example.data.remote.sync.CloudBackend
import com.example.data.remote.LoginRateLimiter
import com.example.data.remote.sync.PendingSubmitItem
import com.example.data.remote.sync.RealtimeSyncCallbacks
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.data.remote.sync.SessionCheckResult
import com.example.data.repository.SarimSyncAndBackupRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

interface ContractBackendHarness : AutoCloseable {
  val backend: CloudBackend
  fun createDao(name: String): Pair<SarimDao, () -> Unit>
  fun seedAuthUser(
    uid: String,
    email: String,
    password: String,
    displayName: String = "",
    disabled: Boolean = false,
    providerIds: List<String> = listOf("password"),
  )
  fun issuePasswordResetCode(email: String): String
  fun seedCloudDoc(path: String, data: Map<String, Any?>)
  fun readCloudDoc(path: String): Map<String, Any?>?
  fun deleteCloudDoc(path: String)
  fun listCloudDocs(collectionPath: String): Map<String, Map<String, Any?>>
  fun forceNextSessionUser(
    uid: String,
    email: String,
    displayName: String = "",
    providerIds: List<String> = listOf("password"),
  )
  fun resetAll()
}

abstract class CloudBackendContractSuite {

  protected abstract fun createHarness(): ContractBackendHarness

  private lateinit var harness: ContractBackendHarness
  private val cleanups = mutableListOf<() -> Unit>()

  @Before
  fun setUpContract() {
    LoginRateLimiter.recordSuccess()
    SarimUuid.clearDeviceState()
    harness = createHarness()
    harness.resetAll()
  }

  @After
  fun tearDownContract() {
    runCatching { harness.backend.stopRealtimeListeners() }
    cleanups.reversed().forEach { runCatching { it() } }
    cleanups.clear()
    runCatching { harness.close() }
    LoginRateLimiter.recordSuccess()
    SarimUuid.clearDeviceState()
  }

  private fun newDao(name: String = "dao"): SarimDao {
    val (dao, closeFn) = harness.createDao(name)
    cleanups += closeFn
    return dao
  }

  private fun noOpLastSync(): LastSyncStore = object : LastSyncStore {
    override suspend fun setLastSync(millis: Long) = Unit
  }

  private suspend fun signInAdmin(
    uid: String = "u_owner",
    email: String = "owner@sarim.test",
    password: String = "Pass@1234",
    name: String = "Owner",
  ) {
    harness.seedAuthUser(uid = uid, email = email, password = password, displayName = name)
    harness.seedCloudDoc(
      "users/$uid",
      mapOf(
        "email" to email,
        "displayName" to name,
        "roles" to listOf("admin"),
        "approved" to true,
      ),
    )
    val res = harness.backend.signInWithCredentials(email, password)
    assertTrue("Expected admin sign-in to succeed: ${res.exceptionOrNull()}", res.isSuccess)
    val check = harness.backend.checkUserApprovedAndLoadSession(res.getOrThrow(), isOnline = true)
    assertTrue("Expected Allowed session check, got $check", check is SessionCheckResult.Allowed)
  }

  @Test
  fun signIn_rateLimit_sessionCheck_andVerifyPassword() = runBlocking {
    val backend = harness.backend
    harness.seedAuthUser("u_disabled", "disabled@sarim.test", "Secret123!", "Disabled", disabled = true)
    harness.seedAuthUser("u_rep", "rep@sarim.test", "RepPass123!", "Rep User")

    // 1. Disabled user error must NOT trigger LoginRateLimiter failures
    val disRes = backend.signInWithCredentials("disabled@sarim.test", "Secret123!")
    assertTrue(disRes.isFailure)
    assertTrue(disRes.exceptionOrNull()!!.message!!.contains("disabled", ignoreCase = true))
    assertFalse(LoginRateLimiter.isLockedOut())

    // 2. Five wrong-password attempts trigger lockout without sleeping in LoginRateLimiter test
    repeat(LoginRateLimiter.MAX_ATTEMPTS - 1) {
      LoginRateLimiter.recordFailure()
    }
    LoginRateLimiter.recordFailure()
    assertTrue(LoginRateLimiter.isLockedOut())
    val lockedRes = backend.signInWithCredentials("rep@sarim.test", "RepPass123!")
    assertTrue(lockedRes.isFailure)
    assertTrue(lockedRes.exceptionOrNull()!!.message!!.contains("Too many", ignoreCase = true))

    // 3. Reset limiter and sign in validly
    LoginRateLimiter.recordSuccess()
    val signInRes = backend.signInWithCredentials("rep@sarim.test", "RepPass123!")
    assertTrue(signInRes.isSuccess)
    val user = signInRes.getOrThrow()
    assertEquals("u_rep", user.uid)
    assertEquals("u_rep", backend.currentSyncUser()?.uid)

    // 4. Offline check returns OfflineFallback without clearing session
    assertEquals(SessionCheckResult.OfflineFallback, backend.checkUserApprovedAndLoadSession(user, isOnline = false))
    assertNotNull(backend.currentSyncUser())

    // 5. Missing /users/{uid} -> Denied and clears currentSyncUser
    val missingRes = backend.checkUserApprovedAndLoadSession(user, isOnline = true)
    assertTrue("Expected Denied for missing /users doc, got $missingRes", missingRes is SessionCheckResult.Denied)
    assertNull(backend.currentSyncUser())

    // 6. Re-sign in and test approved=false -> Denied + signed out
    assertTrue(backend.signInWithCredentials("rep@sarim.test", "RepPass123!").isSuccess)
    harness.seedCloudDoc(
      "users/u_rep",
      mapOf("email" to "rep@sarim.test", "displayName" to "Rep User", "roles" to listOf("rep"), "approved" to false),
    )
    val suspendedRes = backend.checkUserApprovedAndLoadSession(user, isOnline = true)
    assertTrue("Expected Denied for approved=false, got $suspendedRes", suspendedRes is SessionCheckResult.Denied)
    assertNull(backend.currentSyncUser())

    // 7. Re-sign in with valid workspace member doc -> Allowed, workspace root resolves, patches authProviders/lastLoginAt
    assertTrue(backend.signInWithCredentials("rep@sarim.test", "RepPass123!").isSuccess)
    harness.seedCloudDoc(
      "users/u_rep",
      mapOf(
        "email" to "rep@sarim.test",
        "displayName" to "Rep User",
        "roles" to listOf("rep"),
        "approved" to true,
        "ownerUid" to "u_master",
      ),
    )
    val allowedRes = backend.checkUserApprovedAndLoadSession(user, isOnline = true)
    assertTrue(allowedRes is SessionCheckResult.Allowed)
    val session = (allowedRes as SessionCheckResult.Allowed).session
    assertEquals("u_master", session.ownerUid)
    assertEquals(listOf("rep"), session.roles)
    assertEquals("u_master", backend.resolveWorkspaceRootUid())

    val patchedUserDoc = harness.readCloudDoc("users/u_rep")
    assertNotNull(patchedUserDoc)
    assertNotNull(patchedUserDoc!!["lastLoginAt"])
    assertEquals(listOf("password"), patchedUserDoc["authProviders"])

    // 8. verifyCurrentUserPassword matches right password and rejects wrong password
    assertTrue(backend.verifyCurrentUserPassword("RepPass123!").isSuccess)
    assertTrue(backend.verifyCurrentUserPassword("WrongPass!").isFailure)

    // 9. Google-only (no "password" provider) bypasses verifyCurrentUserPassword cleanly
    harness.seedAuthUser(
      uid = "u_google",
      email = "google@sarim.test",
      password = "",
      displayName = "Google User",
      providerIds = listOf("google.com"),
    )
    harness.forceNextSessionUser(
      uid = "u_google",
      email = "google@sarim.test",
      displayName = "Google User",
      providerIds = listOf("google.com"),
    )
    assertTrue(backend.verifyCurrentUserPassword("anything").isSuccess)
  }

  @Test
  fun passwordReset_andAdminUpdateRegisteredAccountPassword() = runBlocking {
    val backend = harness.backend
    signInAdmin(uid = "u_admin", email = "admin@sarim.test", password = "AdminPass1!", name = "Admin")
    harness.seedAuthUser(uid = "u_staff", email = "staff@sarim.test", password = "StaffPass1!", displayName = "Staff")
    harness.seedCloudDoc(
      "users/u_staff",
      mapOf("email" to "staff@sarim.test", "displayName" to "Staff", "roles" to listOf("staff"), "approved" to true, "ownerUid" to "u_admin"),
    )

    // Password reset code flow
    assertTrue(backend.sendPasswordReset("staff@sarim.test").isSuccess)
    val oob = harness.issuePasswordResetCode("staff@sarim.test")
    val verifiedEmail = backend.verifyPasswordResetCode(oob)
    assertEquals("staff@sarim.test", verifiedEmail.getOrThrow())
    assertTrue(backend.verifyPasswordResetCode("bad_code_999").isFailure)
    assertTrue(backend.confirmPasswordReset(oob, "StaffPass2!").isSuccess)

    // Other user: blank password -> NeedsResetEmail; wrong password -> NeedsResetEmail; right password -> Updated
    val staffEntity = AppAccountEntity(
      id = "u_staff",
      uid = "u_staff",
      email = "staff@sarim.test",
      name = "Staff",
      rolesCsv = "STAFF",
      approved = true,
      ownerUid = "u_admin",
    )
    assertTrue(
      backend.adminUpdateRegisteredAccountPassword(Unit, Unit, staffEntity, "", "StaffPass3!") is AdminPasswordUpdateResult.NeedsResetEmail,
    )
    assertTrue(
      backend.adminUpdateRegisteredAccountPassword(Unit, Unit, staffEntity, "WrongCurrent!", "StaffPass3!") is AdminPasswordUpdateResult.NeedsResetEmail,
    )
    val otherUpdated = backend.adminUpdateRegisteredAccountPassword(Unit, Unit, staffEntity, "StaffPass2!", "StaffPass3!")
    assertEquals(AdminPasswordUpdateResult.Updated, otherUpdated)

    // Self password update via adminUpdateRegisteredAccountPassword
    val selfEntity = AppAccountEntity(
      id = "u_admin",
      uid = "u_admin",
      email = "admin@sarim.test",
      name = "Admin",
      rolesCsv = "ADMIN",
      approved = true,
    )
    assertTrue(
      backend.adminUpdateRegisteredAccountPassword(Unit, Unit, selfEntity, "WrongAdmin!", "AdminPass2!") is AdminPasswordUpdateResult.Failure,
    )
    val selfUpdated = backend.adminUpdateRegisteredAccountPassword(Unit, Unit, selfEntity, "AdminPass1!", "AdminPass2!")
    assertEquals(AdminPasswordUpdateResult.Updated, selfUpdated)
    val selfDoc = harness.readCloudDoc("users/u_admin")!!
    assertTrue((selfDoc["authProviders"] as? List<*>)?.contains("password") == true)

    // Confirm both new passwords can actually sign in
    LoginRateLimiter.recordSuccess()
    assertTrue(backend.signInWithCredentials("staff@sarim.test", "StaffPass3!").isSuccess)
    assertTrue(backend.signInWithCredentials("admin@sarim.test", "AdminPass2!").isSuccess)
  }

  @Test
  fun syncUpDown_mergeNullDeletes_singletons_outbox_diagnostics_andQuota() = runBlocking {
    val backend = harness.backend
    signInAdmin(uid = "u_ws", email = "ws@sarim.test", password = "Pass@1234", name = "WS")

    var totalReads = 0
    var totalWrites = 0
    backend.onQuotaEvent = { r, w ->
      totalReads += r
      totalWrites += w
    }

    // 1. Push collection batch & verify merge null deletes existing field
    assertEquals(
      1,
      backend.pushCollectionBatch(
        SarimFirestoreSchema.COL_SALES,
        listOf(
          "s1" to mapOf("id" to "s1", "customerName" to "Ali", "obsoleteTag" to "old", "totalValue" to 500.0),
        ),
      ).getOrThrow(),
    )
    val pushed1 = harness.readCloudDoc("users/u_ws/${SarimFirestoreSchema.COL_SALES}/s1")!!
    assertEquals("old", pushed1["obsoleteTag"])
    assertNotNull("pushCollectionBatch must stamp updatedAt", pushed1["updatedAt"])

    backend.pushCollectionBatch(
      SarimFirestoreSchema.COL_SALES,
      listOf(
        "s1" to mapOf("id" to "s1", "customerName" to "Ali", "obsoleteTag" to null, "updatedAt" to 12345L),
      ),
    ).getOrThrow()
    val pushed2 = harness.readCloudDoc("users/u_ws/${SarimFirestoreSchema.COL_SALES}/s1")!!
    assertFalse("Merge write with null must delete obsoleteTag", pushed2.containsKey("obsoleteTag"))
    assertEquals("Ali", pushed2["customerName"])

    // 2. Pagination (>300 docs) + _placeholder filtering + single-counted reads
    harness.seedCloudDoc("users/u_ws/${SarimFirestoreSchema.COL_INVENTORY}/_placeholder", mapOf("_placeholder" to true))
    val bulkInv = (1..305).map { idx ->
      val id = "mat_%03d".format(idx)
      id to mapOf("id" to id, "name" to "Material $idx", "updatedAt" to 1_000L + idx)
    }
    assertEquals(305, backend.pushCollectionBatch(SarimFirestoreSchema.COL_INVENTORY, bulkInv).getOrThrow())

    totalReads = 0
    val fetchedInv = backend.fetchCollectionDocs(SarimFirestoreSchema.COL_INVENTORY).getOrThrow()
    assertEquals(305, fetchedInv.size)
    assertFalse(fetchedInv.any { it.first == "_placeholder" })
    assertEquals(306, totalReads)

    // 3. Singletons + fetchSingleCloudDoc
    backend.pushSingletonDoc(SarimFirestoreSchema.COL_SETTINGS, "config", mapOf("repProfile" to "Bilal", "settings" to mapOf("fyCloseCount" to 2))).getOrThrow()
    val cfg = backend.fetchSingletonDoc(SarimFirestoreSchema.COL_SETTINGS, "config").getOrThrow()
    assertEquals("Bilal", cfg?.get("repProfile"))
    assertNotNull(backend.fetchSingleCloudDoc(SarimFirestoreSchema.COL_SALES, "s1").getOrThrow())
    assertNull(backend.fetchSingleCloudDoc(SarimFirestoreSchema.COL_SALES, "missing_id").getOrThrow())

    // 4. Outbox draining: ungated vs gated (collection vs singleton)
    val directOp = NdappOutboxEntity(
      id = "ob_direct",
      action = "set",
      collection = SarimFirestoreSchema.COL_CUSTOMERS,
      docId = "cust_1",
      payload = """{"id":"cust_1","name":"Khan"}""",
    )
    assertTrue(backend.drainOutboxOp(directOp, isGated = false).isSuccess)
    assertEquals("Khan", harness.readCloudDoc("users/u_ws/${SarimFirestoreSchema.COL_CUSTOMERS}/cust_1")?.get("name"))

    val gatedOp = NdappOutboxEntity(
      id = "ob_gated",
      action = "set",
      collection = SarimFirestoreSchema.COL_CUSTOMERS,
      docId = "cust_2",
      payload = """{"id":"cust_2","name":"Afridi"}""",
    )
    assertTrue(
      backend.drainOutboxOp(
        op = gatedOp,
        isGated = true,
        whoUid = "u_rep1",
        whoName = "Rep One",
        whoEmail = "rep1@sarim.test",
        isEdit = false,
      ).isSuccess,
    )
    val pid = SarimFirestoreSchema.pendingId(SarimFirestoreSchema.COL_CUSTOMERS, "cust_2")
    assertNotNull(harness.readCloudDoc("users/u_ws/${SarimFirestoreSchema.COL_PENDING}/$pid"))
    assertNull(harness.readCloudDoc("users/u_ws/${SarimFirestoreSchema.COL_CUSTOMERS}/cust_2"))

    val gatedNonGatedSingleton = NdappOutboxEntity(
      id = "ob_skip",
      action = "set",
      collection = SarimFirestoreSchema.COL_STORES,
      docId = "list",
      payload = """{"stores":[]}""",
    )
    assertTrue(backend.drainOutboxOp(gatedNonGatedSingleton, isGated = true).isSuccess)
    assertNull(harness.readCloudDoc("users/u_ws/${SarimFirestoreSchema.COL_PENDING}/${SarimFirestoreSchema.pendingId(SarimFirestoreSchema.COL_STORES, "list")}"))

    // 5. Diagnostics & single read accounting
    totalReads = 0
    val diag = backend.fetchLiveDatabaseDiagnostics("u_ws").getOrThrow()
    assertEquals(305, diag.collectionCounts[SarimFirestoreSchema.COL_INVENTORY])
    assertEquals(1, diag.collectionCounts[SarimFirestoreSchema.COL_SALES])
    assertTrue(diag.configDocs["settings/config"]?.exists == true)
    assertFalse(diag.configDocs["formulas/config"]?.exists == true)
    // 15 collections checked (13 record + deletions + photos; min 1 read each for empty cols) + 7 config docs = 1*1 + 306 + 1*1 + 12*1 + 7 = 327
    assertEquals(327, totalReads)
  }

  @Test
  fun deletes_andRecycleBinRestore_roundTrip_commitAndPurgeTombstones() = runBlocking {
    val backend = harness.backend
    signInAdmin(uid = "u_sync", email = "sync@sarim.test", password = "Pass@1234", name = "Sync Admin")
    val session = AccountSessionInfo(uid = "u_sync", email = "sync@sarim.test", name = "Sync Admin", roles = listOf("admin"))

    val daoA = newDao("deviceA")
    val daoB = newDao("deviceB")
    val repoA = SarimSyncAndBackupRepository(daoA, backend, noOpLastSync())
    val repoB = SarimSyncAndBackupRepository(daoB, backend, noOpLastSync())

    val ts1 = System.currentTimeMillis()
    daoA.upsertCustomer(CustomerEntity(id = "c_1", name = "Zain Traders", isRepCustomer = false, syncPending = true, updatedAt = ts1))
    daoA.upsertSale(
      SaleTransactionEntity(
        id = "sale_1",
        dateEpoch = ts1,
        mode = "SALE",
        customerId = "c_1",
        customerName = "Zain Traders",
        quantityKg = 10.0,
        pricePerKg = 400.0,
        totalValue = 4000.0,
        paymentType = "CASH",
        amountReceived = 4000.0,
        syncPending = true,
        createdAt = ts1,
        updatedAt = ts1,
      ),
    )

    // Device A pushes customer & sale to cloud
    assertTrue(repoA.syncWithFirestore(isGated = false, session = session).isSuccess)
    assertNotNull(harness.readCloudDoc("users/u_sync/${SarimFirestoreSchema.COL_SALES}/sale_1"))

    // Device B pulls active customer & sale
    assertTrue(repoB.syncWithFirestore(isGated = false, session = session).isSuccess)
    assertEquals(1, daoB.getAllSales().count { !it.isDeleted })

    // Device A soft-deletes sale and syncs up deletion tombstone
    val tsDel = ts1 + 1000L
    daoA.softDeleteSale("sale_1", tsDel)
    daoA.upsertDeletion(
      DeletionTombstoneEntity(
        id = "sale_1",
        recordId = "sale_1",
        collection = SarimFirestoreSchema.COL_SALES,
        recordType = SarimFirestoreSchema.COL_SALES,
        deletedAt = tsDel,
        expiresAt = tsDel + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS,
        syncedToCloud = false,
        displayName = "SALE: Zain Traders",
        displayDetail = "10.0 kg · CASH",
        displayAmount = "4000.0",
        deletedBy = "Sync Admin",
      ),
    )
    assertTrue(repoA.syncWithFirestore(isGated = false, session = session).isSuccess)
    assertNull("Cloud sale doc must be deleted when tombstone synced", harness.readCloudDoc("users/u_sync/${SarimFirestoreSchema.COL_SALES}/sale_1"))
    assertNotNull("Cloud deletion tombstone must exist", harness.readCloudDoc("users/u_sync/${SarimFirestoreSchema.COL_DELETIONS}/sale_1"))

    // Device B pulls deletion tombstone -> sale_1 moves into Device B's Recycle Bin
    assertTrue(repoB.syncWithFirestore(isGated = false, session = session).isSuccess)
    assertTrue(daoB.getAllSales().none { !it.isDeleted })
    val binItemsB = repoB.getRecycleBinItems()
    val binSale = binItemsB.firstOrNull { it.id == "sale_1" }
    assertNotNull("Device B must see deleted sale in Recycle Bin", binSale)

    // Device B restores sale_1 -> syncWithFirestore restores cloud doc and removes cloud tombstone
    repoB.restoreRecycleItem(binSale!!)
    assertTrue(repoB.syncWithFirestore(isGated = false, session = session).isSuccess)
    assertNotNull("Restored sale must exist in cloud again", harness.readCloudDoc("users/u_sync/${SarimFirestoreSchema.COL_SALES}/sale_1"))
    assertNull("Cloud tombstone must be removed on restore", harness.readCloudDoc("users/u_sync/${SarimFirestoreSchema.COL_DELETIONS}/sale_1"))

    // commitCollectionChanges + purgeDeletionTombstones (single-counted reads)
    assertEquals(
      2,
      backend.commitCollectionChanges(
        collection = SarimFirestoreSchema.COL_SALES,
        deleteIds = listOf("sale_1"),
        writes = listOf(mapOf("id" to "merged_1", "isMerged" to true, "totalValue" to 900.0)),
      ).getOrThrow(),
    )
    assertNull(harness.readCloudDoc("users/u_sync/${SarimFirestoreSchema.COL_SALES}/sale_1"))
    assertEquals(true, harness.readCloudDoc("users/u_sync/${SarimFirestoreSchema.COL_SALES}/merged_1")?.get("isMerged"))

    val delT = DeletionTombstoneEntity(
      id = "del_extra",
      recordId = "del_extra",
      collection = SarimFirestoreSchema.COL_SALES,
      recordType = SarimFirestoreSchema.COL_SALES,
      deletedAt = tsDel,
      expiresAt = tsDel + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS,
      syncedToCloud = false,
    )
    assertEquals(1, backend.pushDeletionTombstones(listOf(delT)).getOrThrow())
    var purgeReads = 0
    var purgeWrites = 0
    backend.onQuotaEvent = { r, w ->
      purgeReads += r
      purgeWrites += w
    }
    assertEquals(1, backend.purgeDeletionTombstones().getOrThrow())
    assertEquals(1, purgeReads)
    assertEquals(1, purgeWrites)
    assertTrue(harness.listCloudDocs("users/u_sync/${SarimFirestoreSchema.COL_DELETIONS}").isEmpty())
  }

  @Test
  fun approvals_submitOwnCommitDiscardDeleteOwnPending() = runBlocking {
    val backend = harness.backend
    signInAdmin(uid = "u_owner", email = "owner@sarim.test", password = "Pass@1234", name = "Owner")

    // Member submits two pending items (1 set, 1 delete) and another user submits a third
    val submitCount = backend.submitPendingBatch(
      items = listOf(
        PendingSubmitItem(
          collection = SarimFirestoreSchema.COL_EXPENSES,
          docId = "exp_1",
          action = "set",
          data = mapOf("id" to "exp_1", "name" to "Tea", "amount" to 250.0),
          isEdit = false,
        ),
        PendingSubmitItem(
          collection = SarimFirestoreSchema.COL_EXPENSES,
          docId = "exp_del",
          action = "delete",
          data = null,
          isEdit = false,
        ),
      ),
      whoUid = "u_staff_1",
      whoName = "Staff One",
      whoEmail = "s1@sarim.test",
    ).getOrThrow()
    assertEquals(2, submitCount)

    backend.submitPendingBatch(
      items = listOf(
        PendingSubmitItem(
          collection = SarimFirestoreSchema.COL_EXPENSES,
          docId = "exp_other",
          action = "set",
          data = mapOf("id" to "exp_other", "name" to "Fuel", "amount" to 500.0),
        ),
      ),
      whoUid = "u_staff_2",
      whoName = "Staff Two",
      whoEmail = "s2@sarim.test",
    ).getOrThrow()

    val ownPending = backend.fetchOwnPendingDocs("u_staff_1").getOrThrow()
    assertEquals(2, ownPending.size)
    assertTrue(ownPending.all { (id, _) -> id.startsWith("${SarimFirestoreSchema.COL_EXPENSES}__") })

    // Seed pre-existing exp_del & tombstone for exp_1 so commitApprovalsBatch exercises delete & tombstone clear
    harness.seedCloudDoc("users/u_owner/${SarimFirestoreSchema.COL_EXPENSES}/exp_del", mapOf("id" to "exp_del", "name" to "Old"))
    harness.seedCloudDoc("users/u_owner/${SarimFirestoreSchema.COL_DELETIONS}/exp_1", mapOf("id" to "exp_1"))

    val approveSet = ApprovalRequestEntity(
      id = SarimFirestoreSchema.pendingId(SarimFirestoreSchema.COL_EXPENSES, "exp_1"),
      submittedBy = "Staff One",
      submittedRole = "STAFF",
      category = "Expenses",
      actionKind = "New",
      targetSummary = "New expense",
      targetCollection = SarimFirestoreSchema.COL_EXPENSES,
      docId = "exp_1",
      action = "set",
      payloadJson = """{"id":"exp_1","name":"Tea","amount":250.0}""",
      submittedByUid = "u_staff_1",
      submittedByEmail = "s1@sarim.test",
    )
    val approveDelete = ApprovalRequestEntity(
      id = SarimFirestoreSchema.pendingId(SarimFirestoreSchema.COL_EXPENSES, "exp_del"),
      submittedBy = "Staff One",
      submittedRole = "STAFF",
      category = "Expenses",
      actionKind = "Delete",
      targetSummary = "Delete expense",
      targetCollection = SarimFirestoreSchema.COL_EXPENSES,
      docId = "exp_del",
      action = "delete",
      payloadJson = "{}",
      submittedByUid = "u_staff_1",
      submittedByEmail = "s1@sarim.test",
    )
    assertEquals(2, backend.commitApprovalsBatch(listOf(approveSet, approveDelete), "u_owner", "Owner").getOrThrow())

    val committedExp = harness.readCloudDoc("users/u_owner/${SarimFirestoreSchema.COL_EXPENSES}/exp_1")!!
    assertEquals("Owner", committedExp["approvedBy"])
    assertNotNull(committedExp["updatedAt"])
    assertNull("Approving set must delete prior tombstone", harness.readCloudDoc("users/u_owner/${SarimFirestoreSchema.COL_DELETIONS}/exp_1"))
    assertNull("Approving delete must delete target doc", harness.readCloudDoc("users/u_owner/${SarimFirestoreSchema.COL_EXPENSES}/exp_del"))
    assertNotNull("Approving delete must create tombstone", harness.readCloudDoc("users/u_owner/${SarimFirestoreSchema.COL_DELETIONS}/exp_del"))
    assertEquals(
      "approved",
      harness.readCloudDoc("users/u_owner/${SarimFirestoreSchema.COL_PENDING}/${approveSet.id}")?.get("status"),
    )

    // Discard exp_other
    val discardReq = ApprovalRequestEntity(
      id = SarimFirestoreSchema.pendingId(SarimFirestoreSchema.COL_EXPENSES, "exp_other"),
      submittedBy = "Staff Two",
      submittedRole = "STAFF",
      category = "Expenses",
      actionKind = "New",
      targetSummary = "New expense",
      targetCollection = SarimFirestoreSchema.COL_EXPENSES,
      docId = "exp_other",
      action = "set",
      payloadJson = """{"id":"exp_other"}""",
      submittedByUid = "u_staff_2",
      submittedByEmail = "s2@sarim.test",
    )
    assertEquals(1, backend.discardApprovalsBatch(listOf(discardReq), "u_owner", "Owner").getOrThrow())
    assertEquals(
      "discarded",
      harness.readCloudDoc("users/u_owner/${SarimFirestoreSchema.COL_PENDING}/${discardReq.id}")?.get("status"),
    )
    assertNull(harness.readCloudDoc("users/u_owner/${SarimFirestoreSchema.COL_EXPENSES}/exp_other"))

    // Delete own pending doc
    backend.deleteOwnPendingDoc(discardReq.id)
    assertNull(harness.readCloudDoc("users/u_owner/${SarimFirestoreSchema.COL_PENDING}/${discardReq.id}"))
  }

  @Test
  fun adminAccounts_prepareAdoptFinalizeLoadRolesToggleRemove() = runBlocking {
    val backend = harness.backend
    signInAdmin(uid = "u_admin", email = "admin@sarim.test", password = "Pass@1234", name = "Admin")

    // 1. Prepare brand new account -> Ready
    val prepNew = backend.prepareAdminAccount("new@sarim.test", "InitPass1!", "New Member", listOf("sales"), "u_admin").getOrThrow()
    assertTrue("Expected Ready, got $prepNew", prepNew is AdminAccountPrepareResult.Ready)
    val newUid = (prepNew as AdminAccountPrepareResult.Ready).uid

    // 2. Finalize writes /users/{uid} and /users/{wsUid}/settings/accounts
    val finalized = backend.finalizeAdminAccount(newUid, "new@sarim.test", "New Member", listOf("sales"), "u_admin").getOrThrow()
    assertEquals(newUid, finalized.uid)
    assertEquals("u_admin", harness.readCloudDoc("users/$newUid")?.get("ownerUid"))

    // 3. Collision checks
    val wrongCollision = backend.prepareAdminAccount("new@sarim.test", "WrongPass!", "New Member", listOf("sales"), "u_admin").getOrThrow()
    assertTrue(wrongCollision is AdminAccountPrepareResult.Blocked)

    harness.seedAuthUser("u_other_ws", "other@sarim.test", "OtherPass1!", "Other")
    harness.seedCloudDoc("users/u_other_ws", mapOf("email" to "other@sarim.test", "ownerUid" to "u_different_owner", "roles" to listOf("rep"), "approved" to true))
    val crossWs = backend.prepareAdminAccount("other@sarim.test", "OtherPass1!", "Other", listOf("rep"), "u_admin").getOrThrow()
    assertTrue(crossWs is AdminAccountPrepareResult.Blocked)

    harness.seedAuthUser("u_adopt", "adopt@sarim.test", "AdoptPass1!", "Adoptable")
    val adoptable = backend.prepareAdminAccount("adopt@sarim.test", "AdoptPass1!", "Adoptable", listOf("rep"), "u_admin").getOrThrow()
    assertTrue("Expected NeedsAdoptConfirm, got $adoptable", adoptable is AdminAccountPrepareResult.NeedsAdoptConfirm)

    // 4. Stale UID in settings/accounts is pruned by loadWorkspaceAccounts
    val staleIdx = listOf(
      mapOf("uid" to newUid, "email" to "new@sarim.test", "name" to "New Member", "roles" to listOf("sales"), "approved" to true, "ownerUid" to "u_admin"),
      mapOf("uid" to "u_ghost", "email" to "ghost@sarim.test", "name" to "Ghost", "roles" to listOf("sales"), "approved" to true, "ownerUid" to "u_admin"),
    )
    harness.seedCloudDoc("users/u_admin/${SarimFirestoreSchema.COL_SETTINGS}/accounts", mapOf("accounts" to staleIdx))
    val loaded = backend.loadWorkspaceAccounts("u_admin").getOrThrow()
    assertTrue(loaded.any { it.uid == newUid })
    assertFalse("Deleted UID in accounts index must be filtered out", loaded.any { it.uid == "u_ghost" })

    // 5. Update roles (clearing legacy `role`), toggle approval (sets forceLogout), remove account
    harness.seedCloudDoc("users/$newUid", (harness.readCloudDoc("users/$newUid") ?: emptyMap()) + ("role" to "legacy_admin"))
    assertTrue(backend.adminUpdateAccountRoles(finalized, listOf("rep", "sales"), "u_admin").isSuccess)
    val afterRoles = harness.readCloudDoc("users/$newUid")!!
    assertFalse("Legacy role field must be deleted", afterRoles.containsKey("role"))
    assertEquals(listOf("rep", "sales"), afterRoles["roles"])

    assertTrue(backend.adminToggleAccountApproval(finalized, newApproved = false, wsUid = "u_admin").isSuccess)
    val afterSuspend = harness.readCloudDoc("users/$newUid")!!
    assertEquals(false, afterSuspend["approved"])
    assertNotNull(afterSuspend["forceLogout"])

    assertTrue(backend.adminRemoveAccount(finalized, "u_admin").isSuccess)
    assertNull("Removed user doc must be deleted", harness.readCloudDoc("users/$newUid"))
    val finalAccts = backend.loadWorkspaceAccounts("u_admin").getOrThrow()
    assertFalse(finalAccts.any { it.uid == newUid })
  }

  @Test
  fun realtimeListeners_deliverUpdatesAndForceSignOut() = runBlocking {
    val backend = harness.backend
    signInAdmin(uid = "u_rt", email = "rt@sarim.test", password = "Pass@1234", name = "RT Admin")

    val settingsSeen = CompletableDeferred<Map<String, Any>>()
    val pendingSeen = CompletableDeferred<List<ApprovalRequestEntity>>()
    val saleUpsertSeen = CompletableDeferred<List<Pair<String, Map<String, Any>>>>()
    val deletionUpsertSeen = CompletableDeferred<List<Pair<String, Map<String, Any>>>>()
    val pingSeen = CompletableDeferred<List<String>>()
    val forceSignOutSeen = CompletableDeferred<String>()
    val afterStopEvents = AtomicInteger(0)
    val stopped = java.util.concurrent.atomic.AtomicBoolean(false)

    val sessionStart = System.currentTimeMillis() - 10_000L
    val callbacks = object : RealtimeSyncCallbacks {
      override fun getSessionStartMillis(): Long = sessionStart
      override fun isCurrentlyOnline(): Boolean = true
      override fun onForceSignOut(reason: String) {
        if (stopped.get()) { afterStopEvents.incrementAndGet(); return }
        forceSignOutSeen.complete(reason)
      }
      override fun onSessionDocChanged(info: AccountSessionInfo) = Unit
      override fun onRemotePing(collections: List<String>) {
        if (stopped.get()) { afterStopEvents.incrementAndGet(); return }
        if (collections.contains("sales")) pingSeen.complete(collections)
      }
      override fun onAdminPendingSnapshot(items: List<ApprovalRequestEntity>) {
        if (stopped.get()) { afterStopEvents.incrementAndGet(); return }
        if (items.any { it.docId == "p_sale_1" }) pendingSeen.complete(items)
      }
      override fun onOwnPendingResolved(item: ApprovalRequestEntity) = Unit
      override fun onSettingsConfigDoc(doc: Map<String, Any>) {
        if (stopped.get()) { afterStopEvents.incrementAndGet(); return }
        if (doc["repProfile"] == "Tariq") settingsSeen.complete(doc)
      }
      override fun onTeamDoc(doc: Map<String, Any>) = Unit
      override fun onYearCloseSignal(doc: Map<String, Any>) = Unit
      override fun onStoresDoc(doc: Map<String, Any>) = Unit
      override fun onFormulasDoc(doc: Map<String, Any>) = Unit
      override fun onDailyLedgerDoc(doc: Map<String, Any>) = Unit
      override fun onCategoryDoc(colKey: String, doc: Map<String, Any>) = Unit
      override fun onDeletionsSnapshot(upserts: List<Pair<String, Map<String, Any>>>, removedIds: List<String>) {
        if (stopped.get()) { afterStopEvents.incrementAndGet(); return }
        if (upserts.any { it.first == "del_rt_1" }) deletionUpsertSeen.complete(upserts)
      }
      override fun onPhotosSnapshot(upserts: List<Pair<String, Map<String, Any>>>) = Unit
      override fun onRecordCollectionSnapshot(collection: String, docs: List<Pair<String, Map<String, Any>>>, removedIds: List<String>) {
        if (stopped.get()) { afterStopEvents.incrementAndGet(); return }
        if (collection == SarimFirestoreSchema.COL_SALES && docs.any { it.first == "s_rt_1" }) {
          saleUpsertSeen.complete(docs)
        }
      }
    }

    backend.startRealtimeListeners(
      selfUid = "u_rt",
      wsUid = "u_rt",
      selfEmail = "rt@sarim.test",
      isAdmin = true,
      isGated = false,
      callbacks = callbacks,
    )

    // Mutate cloud state while listeners are active
    val now = System.currentTimeMillis()
    harness.seedCloudDoc("users/u_rt/${SarimFirestoreSchema.COL_SETTINGS}/config", mapOf("repProfile" to "Tariq"))
    harness.seedCloudDoc(
      "users/u_rt/${SarimFirestoreSchema.COL_PENDING}/${SarimFirestoreSchema.pendingId(SarimFirestoreSchema.COL_SALES, "p_sale_1")}",
      SarimFirestoreSchema.buildPendingDocMap(
        collection = SarimFirestoreSchema.COL_SALES,
        docId = "p_sale_1",
        action = "set",
        data = mapOf("id" to "p_sale_1", "totalValue" to 300.0),
        whoUid = "u_rep",
        whoName = "Rep",
        whoEmail = "rep@sarim.test",
        nowMs = now,
      ),
    )
    harness.seedCloudDoc("users/u_rt/${SarimFirestoreSchema.COL_SALES}/s_rt_1", mapOf("id" to "s_rt_1", "totalValue" to 700.0, "updatedAt" to now))
    harness.seedCloudDoc("users/u_rt/${SarimFirestoreSchema.COL_DELETIONS}/del_rt_1", mapOf("id" to "del_rt_1", "recordId" to "del_rt_1", "collection" to "sales"))
    harness.seedCloudDoc(
      "users/u_rt",
      (harness.readCloudDoc("users/u_rt") ?: emptyMap()) + (
        "lastWrite" to mapOf("ts" to (now + 5_000L), "collections" to listOf("sales"))
      ),
    )

    withTimeout(5_000L) {
      assertEquals("Tariq", settingsSeen.await()["repProfile"])
      assertTrue(pendingSeen.await().any { it.docId == "p_sale_1" })
      assertTrue(saleUpsertSeen.await().any { it.first == "s_rt_1" })
      assertTrue(deletionUpsertSeen.await().any { it.first == "del_rt_1" })
      assertTrue(pingSeen.await().contains("sales"))
    }

    // Force sign out on approved=false
    harness.seedCloudDoc(
      "users/u_rt",
      (harness.readCloudDoc("users/u_rt") ?: emptyMap()) + ("approved" to false),
    )
    withTimeout(5_000L) {
      assertTrue(forceSignOutSeen.await().isNotBlank())
    }

    // Stop listeners and verify no more callbacks fire
    backend.stopRealtimeListeners()
    stopped.set(true)
    val countBefore = afterStopEvents.get()
    harness.seedCloudDoc("users/u_rt/${SarimFirestoreSchema.COL_SETTINGS}/config", mapOf("repProfile" to "AfterStop"))
    kotlinx.coroutines.delay(150L)
    assertEquals(countBefore, afterStopEvents.get())

    // Verify gated listener receives onOwnPendingResolved
    val resolvedSeen = CompletableDeferred<ApprovalRequestEntity>()
    val gatedCallbacks = object : RealtimeSyncCallbacks by callbacks {
      override fun onOwnPendingResolved(item: ApprovalRequestEntity) {
        resolvedSeen.complete(item)
      }
      override fun onForceSignOut(reason: String) = Unit
      override fun onAdminPendingSnapshot(items: List<ApprovalRequestEntity>) = Unit
      override fun onSettingsConfigDoc(doc: Map<String, Any>) = Unit
      override fun onDeletionsSnapshot(upserts: List<Pair<String, Map<String, Any>>>, removedIds: List<String>) = Unit
      override fun onRecordCollectionSnapshot(collection: String, docs: List<Pair<String, Map<String, Any>>>, removedIds: List<String>) = Unit
      override fun onRemotePing(collections: List<String>) = Unit
    }
    stopped.set(false)
    harness.seedCloudDoc("users/u_rt", mapOf("email" to "rt@sarim.test", "roles" to listOf("rep"), "approved" to true))
    val ownPid = SarimFirestoreSchema.pendingId(SarimFirestoreSchema.COL_SALES, "p_own_1")
    val resolvedDoc = SarimFirestoreSchema.buildPendingDocMap(
      collection = SarimFirestoreSchema.COL_SALES,
      docId = "p_own_1",
      action = "set",
      data = mapOf("id" to "p_own_1"),
      whoUid = "u_rt",
      whoName = "RT",
      whoEmail = "rt@sarim.test",
      nowMs = now,
    ).toMutableMap().apply {
      this["status"] = "approved"
    }
    backend.startRealtimeListeners("u_rt", "u_rt", "rt@sarim.test", isAdmin = false, isGated = true, callbacks = gatedCallbacks)
    harness.seedCloudDoc("users/u_rt/${SarimFirestoreSchema.COL_PENDING}/$ownPid", resolvedDoc)
    withTimeout(5_000L) {
      val resolved = resolvedSeen.await()
      assertEquals("APPROVED", resolved.status)
    }
  }
}
