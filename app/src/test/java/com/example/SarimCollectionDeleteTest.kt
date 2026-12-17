package com.example

import com.example.data.local.JsonCodecs
import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SarimCollectionDeleteTest {

  @Test
  fun olderCollection_canBeDeleted_evenWhenNewerCollectionHitTheSameSale() {
    val older = SaleTransactionEntity(
      id = "c1", dateEpoch = 1_000L, mode = "COLLECTION", isCollection = true, customerId = "cust1", customerName = "Ali",
      allocationsJson = JsonCodecs.encodeAllocations(listOf(JsonCodecs.AllocationItem("s1", 400.0, false))),
    )
    val newer = SaleTransactionEntity(
      id = "c2", dateEpoch = 2_000L, mode = "COLLECTION", isCollection = true, customerId = "cust1", customerName = "Ali",
      allocationsJson = JsonCodecs.encodeAllocations(listOf(JsonCodecs.AllocationItem("s1", 600.0, true))),
    )
    val sale = SaleTransactionEntity(
      id = "s1", dateEpoch = 0L, mode = "SALE", paymentType = "CREDIT", customerId = "cust1", customerName = "Ali",
      totalValue = 1000.0, partialPaymentReceived = 1000.0, creditReceived = true,
      collectionAllocsJson = JsonCodecs.encodeCollectionAllocs(
        listOf(JsonCodecs.CollectionAllocItem("c1", 400.0, false), JsonCodecs.CollectionAllocItem("c2", 600.0, true)),
      ),
    )
    assertNull(SarimLinkEngine.getCollectionDeleteBlockReason(older, emptyList(), listOf(sale, older, newer)))
    assertEquals(2, JsonCodecs.decodeCollectionAllocs(sale.collectionAllocsJson).size)
  }
}
