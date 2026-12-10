package com.example

import com.example.data.local.CustomerEntity
import com.example.data.local.DesktopDatabase
import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

/** Desktop target: the shared Room schema opens with the bundled SQLite driver and the engine reads it. */
class DesktopDatabaseSmokeTest {
  @Test
  fun roomDatabaseRoundTripsOnDesktop() = runBlocking {
    val file = Files.createTempDirectory("sarim-desktop").resolve("test.sqlite").toFile()
    val dao = DesktopDatabase.getInstance(file).dao()
    dao.upsertCustomer(CustomerEntity(name = "Ali"))
    dao.upsertSale(
      SaleTransactionEntity(
        dateEpoch = 1_700_000_000_000L, mode = "SALE", customerId = "c1", customerName = "Ali",
        totalValue = 1000.0, paymentType = "CREDIT", partialPaymentReceived = 200.0,
      ),
    )
    assertEquals(listOf("Ali"), dao.getAllCustomers().map { it.name })
    // Plain customers run a live ledger: a credit sale always counts in full, nothing is linked or "partly paid".
    assertEquals(1000.0, SarimLinkEngine.partyOutstanding("Ali", dao.getAllSales()), 0.001)
  }
}
