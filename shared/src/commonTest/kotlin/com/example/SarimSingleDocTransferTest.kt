package com.example

import com.example.data.local.PaymentTransferEntity
import com.example.data.local.StockTransferEntity
import com.example.data.remote.SarimFirestorePullMappers
import com.example.data.remote.SarimFirestoreSchema
import kotlin.test.*

/** A transfer syncs as ONE document; the pull side rebuilds the full transfer from it (and still reads old OUT+IN pairs). */
class SarimSingleDocTransferTest {

  private val t0 = 1_735_700_000_000L

  private fun clean(m: Map<String, Any?>): Map<String, Any> =
    m.filterValues { it != null }.mapValues { it.value!! }

  @Test
  fun paymentTransfer_roundTripsFromTheSingleDocument() {
    val tr = PaymentTransferEntity(
      id = "trf1", dateEpoch = t0, fromEntityId = "a", fromEntityName = "Alpha", toEntityId = "b", toEntityName = "Beta",
      amount = 500.0, note = "rent", outDocId = "out1", inDocId = "in1",
    )
    val (out, _) = SarimFirestoreSchema.paymentTransferToOutInMaps(tr)
    val back = SarimFirestorePullMappers.reconstructPaymentTransfers(listOf(out.first to clean(out.second))).single()
    assertEquals("trf1", back.id)
    assertEquals("out1", back.outDocId)
    assertEquals("in1", back.inDocId)
    assertEquals(500.0, back.amount, 0.001)
    assertEquals("b", back.toEntityId)
    assertEquals("Beta", back.toEntityName)
  }

  @Test
  fun paymentTransfer_oldOutPlusInPairStillReads() {
    val tr = PaymentTransferEntity(
      id = "trf2", dateEpoch = t0, fromEntityId = "a", fromEntityName = "Alpha", toEntityId = "b", toEntityName = "Beta",
      amount = 250.0, outDocId = "out2", inDocId = "in2",
    )
    val (out, inn) = SarimFirestoreSchema.paymentTransferToOutInMaps(tr)
    val back = SarimFirestorePullMappers.reconstructPaymentTransfers(
      listOf(out.first to clean(out.second), inn.first to clean(inn.second)),
    ).single()
    assertEquals("in2", back.inDocId)
    assertEquals(250.0, back.amount, 0.001)
  }

  @Test
  fun stockTransfer_roundTripsFromTheSingleDocument() {
    val tr = StockTransferEntity(
      id = "st1", dateEpoch = t0, fromStoreKey = "main", fromStoreName = "MAIN", toStoreKey = "shop", toStoreName = "SHOP",
      quantityKg = 40.0, outDocId = "so1", inDocId = "si1",
    )
    val (out, _) = SarimFirestoreSchema.stockTransferToOutInMaps(tr)
    val back = SarimFirestorePullMappers.reconstructStockTransfers(listOf(out.first to clean(out.second))).single()
    assertEquals("st1", back.id)
    assertEquals("si1", back.inDocId)
    assertEquals("shop", back.toStoreKey)
    assertEquals(40.0, back.quantityKg, 0.001)
  }
}
