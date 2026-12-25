package com.example

import com.example.ui.components.dialogs.dialogHeadline
import com.example.util.feedback.DialogTone
import kotlin.test.Test
import kotlin.test.assertEquals

/** Every dialog header is a single word. */
class SarimDialogHeadlineTest {
  @Test
  fun actionTitlesBecomeTheirAction() {
    assertEquals("Save", dialogHeadline("Save Transaction?", DialogTone.CONFIRM))
    assertEquals("Delete", dialogHeadline("Delete this customer?", DialogTone.PERMANENT, "Delete forever"))
    assertEquals("Update", dialogHeadline("Update Supplier Payable?", DialogTone.CONFIRM))
    assertEquals("Logout", dialogHeadline("Sign out of Sarim?", DialogTone.WARNING))
    assertEquals("Unlink", dialogHeadline("Unlink MAIN?", DialogTone.PERMANENT, "Unlink"))
  }

  @Test
  fun resultTitlesUseTheirAction() {
    assertEquals("Update", dialogHeadline("Password Updated", DialogTone.SUCCESS))
    assertEquals("Send", dialogHeadline("Reset Email Sent", DialogTone.SUCCESS))
    assertEquals("Reverse", dialogHeadline("Year Close Reversed", DialogTone.SUCCESS))
    assertEquals("Done", dialogHeadline("Sync Complete", DialogTone.SUCCESS))
  }

  @Test
  fun blockedAndFailedDialogsAreNeverNamedAfterTheActionTheyRefuse() {
    assertEquals("Error", dialogHeadline("Cannot Delete Entry", DialogTone.WARNING))
    assertEquals("Error", dialogHeadline("Invalid Date", DialogTone.WARNING))
    assertEquals("Error", dialogHeadline("Backup Failed", DialogTone.PERMANENT))
    assertEquals("Warning", dialogHeadline("Type Locked", DialogTone.WARNING))
    assertEquals("Warning", dialogHeadline("Action Not Allowed", DialogTone.WARNING))
    assertEquals("Warning", dialogHeadline("Customer Required", DialogTone.CONFIRM))
    assertEquals("Warning", dialogHeadline("Post-Close Deletions Detected", DialogTone.WARNING))
  }

  @Test
  fun buttonLabelThenToneAreTheFallbacks() {
    assertEquals("Save", dialogHeadline("Are you sure?", DialogTone.CONFIRM, "Save"))
    assertEquals("Confirm", dialogHeadline("Are you sure?", DialogTone.CONFIRM, "OK"))
    assertEquals("Done", dialogHeadline("All good", DialogTone.SUCCESS))
    assertEquals("Warning", dialogHeadline("Low stock", DialogTone.WARNING))
  }

  @Test
  fun otherDialogsFallBackToTheTitlesFirstWord() {
    assertEquals("Select", dialogHeadline("Select Category", DialogTone.CONFIRM, alert = false))
    assertEquals("Main", dialogHeadline("Main Store", DialogTone.CONFIRM, alert = false))
  }
}
