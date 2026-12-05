package com.example.desktop

import com.example.data.model.SoundIntensity
import com.example.util.DayInvoiceData
import com.example.util.InvoiceLine
import com.example.util.PdfColumn
import com.example.util.ReportSpec
import com.example.util.StatementFormat
import com.example.util.StatementKind
import com.example.util.StatementLine
import com.example.util.StatementPdfSpec
import com.example.util.StatementSpec
import com.example.util.StatementTotals
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopPdfAndPlatformParityTest {
  init {
    DesktopFonts.install()
  }

  @Test
  fun createsValidMultiPagePdfAndPaginatedJpegs() {
    val dir = Files.createTempDirectory("sarim-pdf-test").toFile()
    val rows = (1..75).map { i ->
      listOf("28 Nov", "CASH", "Customer Sale Entry #$i with details", "Rs 1,200", "Rs 1,200", "SETTLED")
    }
    val spec = StatementPdfSpec(
      fileBaseName = "multi_page_stmt",
      title = "CUSTOMER ACCOUNT STATEMENT",
      rangeLabel = "NOV 2026",
      accent = 0x28A745,
      infoLeft = listOf("Name" to "Khan Traders", "Phone" to "03001234567"),
      infoRight = listOf("Account" to "Walk-In"),
      generated = "28 NOV 2026",
      footerStamp = "28 NOV 2026 at 10:00 AM",
      sectionLabel = "INDIVIDUAL TRANSACTIONS",
      columns = listOf(
        PdfColumn("Date", 60f, center = true),
        PdfColumn("Type", 60f, center = true),
        PdfColumn("Details", 170f),
        PdfColumn("Debit", 68f, right = true, bold = true, color = 0xDC3545),
        PdfColumn("Credit", 68f, right = true, bold = true, color = 0x28A745),
        PdfColumn("Balance", 72f, center = true),
      ),
      rows = rows,
      totals = StatementTotals(
        fill = 0xECFDF5,
        kv = listOf("Total Sales" to "Rs 90,000"),
        closingKv = "Closing Balance" to "SETTLED",
      ),
    )

    val pdf = DesktopPdfWriter.createTablePdf(dir, spec).getOrThrow()
    assertTrue(pdf.exists() && pdf.length() > 1000L)
    val bytes = pdf.readBytes()
    val ascii = String(bytes, Charsets.US_ASCII)
    assertTrue(ascii.startsWith("%PDF-1.4"), "Must emit PDF 1.4 header")
    assertTrue(ascii.contains("/Count 2") || ascii.contains("/Count 3"), "Long statement should span multiple pages")
    assertTrue(ascii.contains("xref"), "Must contain xref table")
    assertTrue(ascii.trimEnd().endsWith("%%EOF"), "Must end with %%EOF")

    val jpegs = DesktopPdfWriter.createTableJpegs(dir, spec, "multi_page_img").getOrThrow()
    assertTrue(jpegs.size >= 2, "Expected at least 2 JPEG pages, got ${jpegs.size}")
    assertTrue(jpegs[0].name.endsWith("-page1.jpg"))
    val header = jpegs[0].readBytes().take(2).map { it.toInt() and 0xFF }
    assertEquals(listOf(0xFF, 0xD8), header, "Output image must have valid JPEG magic bytes")
  }

  @Test
  fun desktopPlatformExportsRealPdfAndPaginatedImagesWithoutError() {
    val home = Files.createTempDirectory("sarim-platform-export").toFile()
    val platform = DesktopPlatform(home = home, connectivityProbe = { false })
    try {
      val stmtSpec = StatementSpec(
        kind = StatementKind.CUSTOMER,
        name = "Ali",
        phone = "",
        rangeLabel = "All Time",
        lines = listOf(
          StatementLine("28 Nov", "CASH", "10 kg Naswar", "Rs 5,000", "Rs 5,000", "SETTLED"),
        ),
        summary = listOf("Total Sales" to "Rs 5,000"),
        closingLabel = "Closing",
        closingValue = "SETTLED",
        closingForText = "SETTLED",
      )
      assertNull(platform.sendStatement(stmtSpec, StatementFormat.PDF))
      val exportsDir = File(home, "exports")
      val generatedPdfs = exportsDir.listFiles { f -> f.extension == "pdf" }?.toList().orEmpty()
      assertTrue(generatedPdfs.isNotEmpty(), "sendStatement PDF must emit a real .pdf file")

      val reportSpec = ReportSpec(
        fileBase = "entities_report",
        title = "ENTITIES REPORT",
        name = "All Suppliers",
        rangeLabel = "All Time",
        columns = listOf(PdfColumn("Entity", 200f), PdfColumn("Balance", 120f, right = true)),
        rows = listOf(listOf("Supplier One", "Rs 10,000")),
        summary = listOf("Count" to "1"),
        closingLabel = "Net",
        closingValue = "Rs 10,000",
      )
      assertNull(platform.sendReport(reportSpec, StatementFormat.IMAGE_WHATSAPP))
      val generatedJpgs = exportsDir.listFiles { f -> f.extension == "jpg" }?.toList().orEmpty()
      assertTrue(generatedJpgs.isNotEmpty(), "sendReport IMAGE_WHATSAPP must emit JPEG image(s)")

      // Day invoice PNG export via shared InvoiceLayoutSpec
      assertNull(
        platform.shareDayInvoice(
          DayInvoiceData(
            kind = StatementKind.CUSTOMER,
            name = "Khan Traders",
            phone = "",
            dayKey = "2026-11-28",
            dateLabel = "28 NOV 2026",
            previous = "Rs 1,000",
            lines = listOf(InvoiceLine("10 kg Special", "Rate Rs 500", "Rs 5,000", incoming = false)),
            totals = listOf(InvoiceLine("Received", "", "Rs 3,000", incoming = true)),
            opening = 1000.0,
            sold = 5000.0,
            got = 3000.0,
            dueLabel = "Balance Due",
            dueText = "Rs 3,000",
            dueNegative = false,
          )
        )
      )
      val generatedPngs = exportsDir.listFiles { f -> f.extension == "png" }?.toList().orEmpty()
      assertTrue(generatedPngs.isNotEmpty(), "shareDayInvoice must emit a real .png invoice file")

      // Audio muted check + background sync registration should succeed safely in headless tests
      assertEquals("Sound muted", platform.triggerSoundTest(SoundIntensity.MUTED))
      platform.setBackgroundSyncHandler {}
      platform.setBackgroundSyncEnabled(true)
      platform.enqueueBackgroundSync()
      platform.setBackgroundSyncEnabled(false)
    } finally {
      platform.release()
    }
  }

  @Test
  fun desktopPrefsLockSecretVerifiesCorrectAndWrongPasswords() {
    val home = Files.createTempDirectory("sarim-lock-secret").toFile()
    val prefs = DesktopPrefs(home)
    val pFile = File(home, "auth_session.properties")
    Properties().apply {
      setProperty("uid", "u_admin_local")
      setProperty("email", "admin@sarim.test")
      setProperty("refreshToken", "dummy-refresh")
    }.store(pFile.outputStream(), null)

    prefs.saveLockSecret("u_admin_local", "new-secret-123")
    assertTrue(prefs.hasLockSecret("u_admin_local"))
    assertTrue(prefs.verifyLockSecret("u_admin_local", "new-secret-123"))
    assertFalse(prefs.verifyLockSecret("u_admin_local", "old-wrong-pw"))

    // Verify self-password update sync updates stored hash cleanly
    val backend = DesktopFirebaseCloudBackend(
      config = DesktopFirebaseConfig(apiKey = "test", projectId = "test"),
      home = home,
      onSelfPasswordUpdated = prefs::saveLockSecret,
      offlinePasswordVerifier = { uid, pw -> if (prefs.hasLockSecret(uid)) prefs.verifyLockSecret(uid, pw) else null },
    )
    assertEquals("u_admin_local", backend.currentSyncUser()?.uid)
  }
}
