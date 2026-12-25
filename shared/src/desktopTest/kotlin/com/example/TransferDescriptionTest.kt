package com.example

import com.example.data.remote.firestore.SarimFirestoreSchema
import org.junit.Assert.assertEquals
import org.junit.Test

/** Payment transfer notes round-trip in the "Transfer to X: note" description format. */
class TransferDescriptionTest {
  @Test
  fun writesTransferFormat() {
    assertEquals("Transfer to Bank", SarimFirestoreSchema.transferDescription("Transfer to Bank", ""))
    assertEquals("Transfer to Bank: rent", SarimFirestoreSchema.transferDescription("Transfer to Bank", " rent "))
  }

  @Test
  fun readsBackOnlyExactPrefix() {
    assertEquals("rent", SarimFirestoreSchema.transferNoteFromDescription("Transfer to Bank: rent", "Transfer to Bank"))
    assertEquals("", SarimFirestoreSchema.transferNoteFromDescription("Transfer to Bank", "Transfer to Bank"))
    // Older Android-written bare notes, or a note that merely starts with similar words, stay as typed.
    assertEquals("Transfer to bank for rent", SarimFirestoreSchema.transferNoteFromDescription("Transfer to bank for rent", "Transfer to Bank"))
    assertEquals("rent money", SarimFirestoreSchema.transferNoteFromDescription("rent money", "Transfer to Bank"))
  }
}
