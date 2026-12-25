package com.example

import com.example.ui.components.dialogHeadline
import com.example.util.DialogTone
import kotlin.test.Test
import kotlin.test.assertEquals

/** Every dialog header is a single action word. */
class SarimDialogHeadlineTest {
  @Test
  fun sentencesBecomeTheirAction() {
    assertEquals("Save", dialogHeadline("Save Transaction?", DialogTone.CONFIRM))
    assertEquals("Delete", dialogHeadline("Delete this customer?", DialogTone.PERMANENT, "Delete forever"))
    assertEquals("Update", dialogHeadline("Entity updated", DialogTone.SUCCESS))
    assertEquals("Logout", dialogHeadline("Sign out of Sarim?", DialogTone.WARNING))
  }

  @Test
  fun buttonLabelAndToneAreTheFallbacks() {
    assertEquals("Save", dialogHeadline("Are you sure?", DialogTone.CONFIRM, "Save"))
    assertEquals("Confirm", dialogHeadline("Are you sure?", DialogTone.CONFIRM, "OK"))
    assertEquals("Error", dialogHeadline("Network failed", DialogTone.ERROR))
    assertEquals("Warning", dialogHeadline("Low stock", DialogTone.WARNING))
    assertEquals("Done", dialogHeadline("All good", DialogTone.SUCCESS))
  }
}
