package com.example

import com.example.ui.components.dialogs.SarimInbox
import kotlin.test.Test
import kotlin.test.assertEquals

class SarimInboxTest {
  private val inbox = SarimInbox<String>().add("a").add("b")

  @Test
  fun dismissThenUndoRestoresTheMessage() {
    assertEquals("b", inbox.dismiss().current)
    assertEquals(inbox, inbox.dismiss().undo())
  }

  @Test
  fun skipKeepsBothUnread() {
    assertEquals(listOf("b", "a"), inbox.skip().unread)
  }

  @Test
  fun badgeCapsAt99() {
    assertEquals("99+", SarimInbox.badge(100))
  }
}
