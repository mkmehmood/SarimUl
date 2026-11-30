package com.example

import com.example.data.remote.SarimWebSchema
import org.junit.Assert.assertEquals
import org.junit.Test

/** Payment transfer notes round-trip in the web app's "Transfer to X: note" description format. */
class TransferDescriptionTest {
  @Test
  fun writesWebFormat() {
    assertEquals("Transfer to Bank", SarimWebSchema.transferDescription("Transfer to Bank", ""))
    assertEquals("Transfer to Bank: rent", SarimWebSchema.transferDescription("Transfer to Bank", " rent "))
  }

  @Test
  fun readsBackOnlyExactPrefix() {
    assertEquals("rent", SarimWebSchema.transferNoteFromDescription("Transfer to Bank: rent", "Transfer to Bank"))
    assertEquals("", SarimWebSchema.transferNoteFromDescription("Transfer to Bank", "Transfer to Bank"))
    // Older Android-written bare notes, or a note that merely starts with similar words, stay as typed.
    assertEquals("Transfer to bank for rent", SarimWebSchema.transferNoteFromDescription("Transfer to bank for rent", "Transfer to Bank"))
    assertEquals("rent money", SarimWebSchema.transferNoteFromDescription("rent money", "Transfer to Bank"))
  }
}
