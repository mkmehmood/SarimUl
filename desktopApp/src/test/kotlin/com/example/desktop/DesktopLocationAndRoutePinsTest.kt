package com.example.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.example.data.local.CustomerEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.local.SarimDatabase
import com.example.data.model.AppThemeMode
import com.example.data.repository.SarimRepository
import com.example.ui.components.SarimChip
import com.example.ui.components.SarimOsmMapCard
import com.example.ui.components.SarimPlatformUiHooks
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.SarimTheme
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class DesktopLocationAndRoutePinsTest {
  private val servers = mutableListOf<HttpServer>()

  @AfterTest
  fun tearDown() {
    servers.forEach { runCatching { it.stop(0) } }
    servers.clear()
    SarimPlatformUiHooks.locationIsApproximate = false
  }

  private fun startFakeHttpServer(handler: (path: String, query: String?, userAgent: String?) -> Pair<Int, String>): String {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/") { ex ->
      val path = ex.requestURI.path ?: "/"
      val query = ex.requestURI.query
      val ua = ex.requestHeaders.getFirst("User-Agent")
      val (code, body) = handler(path, query, ua)
      val bytes = body.toByteArray(Charsets.UTF_8)
      ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
      ex.sendResponseHeaders(code, bytes.size.toLong())
      ex.responseBody.use { it.write(bytes) }
    }
    server.start()
    servers += server
    return "http://127.0.0.1:${server.address.port}"
  }

  @Test
  fun ipGeolocationAndNominatimReverseGeocodingResolveApproximateLocationWithCache() = runBlocking {
    val ipHits = AtomicInteger(0)
    val nominatimHits = AtomicInteger(0)
    val nominatimUserAgent = AtomicReference<String?>()
    val nominatimQuery = AtomicReference<String?>()

    val base = startFakeHttpServer { path, query, ua ->
      when (path) {
        "/ip1" -> {
          ipHits.incrementAndGet()
          200 to """{"latitude":34.0151,"longitude":71.5249,"city":"Peshawar","region":"Khyber Pakhtunkhwa","country_name":"Pakistan"}"""
        }
        "/reverse" -> {
          nominatimHits.incrementAndGet()
          nominatimUserAgent.set(ua)
          nominatimQuery.set(query)
          200 to """{
            "display_name":"University Town, Peshawar, Khyber Pakhtunkhwa, Pakistan",
            "address":{"suburb":"University Town","city":"Peshawar","state":"Khyber Pakhtunkhwa","country":"Pakistan"}
          }"""
        }
        else -> 404 to "{}"
      }
    }

    var fakeClock = 10_000L
    val provider = DesktopLocationProvider(
      ipEndpoints = listOf("$base/ip1"),
      nominatimReverseTemplate = "$base/reverse?format=jsonv2&lat=%s&lon=%s&zoom=16&addressdetails=1",
      cacheTtlMs = 60_000L,
      nowMs = { fakeClock },
    )

    val home = Files.createTempDirectory("sarim-desktop-loc-ok").toFile()
    val platform = DesktopPlatform(home = home, connectivityProbe = { true }, locationProvider = provider)
    try {
      assertTrue(platform.isApproximateLocation)
      val coords = platform.currentLocationOrNull()
      assertNotNull(coords)
      assertEquals(34.0151, coords.first, 1e-6)
      assertEquals(71.5249, coords.second, 1e-6)
      assertEquals(1, ipHits.get())

      val lookup = provider.locateApproximateAddress()
      assertTrue(lookup.isApproximate)
      assertEquals(34.0151 to 71.5249, lookup.coordinates)
      assertEquals("University Town, Peshawar, Khyber Pakhtunkhwa", lookup.address)
      assertTrue(lookup.statusMessage.contains("Approximate", ignoreCase = true))
      assertTrue(lookup.statusMessage.contains("OpenStreetMap", ignoreCase = true))
      assertEquals(1, ipHits.get(), "Second lookup inside cache TTL must reuse IP fix")
      assertEquals(1, nominatimHits.get())
      assertTrue(nominatimUserAgent.get().orEmpty().contains("SarimDealersDesktop"))
      assertTrue(nominatimQuery.get().orEmpty().contains("lat=34.015100"))
      assertTrue(nominatimQuery.get().orEmpty().contains("lon=71.524900"))

      // Advance past TTL -> fresh fetch allowed
      fakeClock += 120_000L
      val refreshed = provider.locateApproximateAddress()
      assertEquals("University Town, Peshawar, Khyber Pakhtunkhwa", refreshed.address)
      assertEquals(2, ipHits.get())
    } finally {
      platform.release()
    }
  }

  @Test
  fun fallsBackAcrossIpProvidersAndHandlesOfflineGracefully() = runBlocking {
    val base = startFakeHttpServer { path, _, _ ->
      when (path) {
        "/ip1" -> 500 to """{"error":true}"""
        "/ip2" -> 200 to """{"status":"success","lat":"32.9910","lon":"70.6055","city":"Bannu","regionName":"KP","country":"Pakistan"}"""
        "/reverse" -> 503 to """{"error":"busy"}"""
        else -> 404 to "{}"
      }
    }
    val provider = DesktopLocationProvider(
      ipEndpoints = listOf("$base/ip1", "$base/ip2"),
      nominatimReverseTemplate = "$base/reverse?format=jsonv2&lat=%s&lon=%s",
    )

    val result = provider.locateApproximateAddress()
    assertTrue(result.isApproximate)
    assertEquals(32.9910, result.coordinates?.first ?: 0.0, 1e-6)
    assertEquals(70.6055, result.coordinates?.second ?: 0.0, 1e-6)
    assertEquals("Bannu, KP, Pakistan", result.address)
    assertTrue(result.statusMessage.contains("Approximate", ignoreCase = true))

    // Offline connectivity probe returns null coordinates without blocking
    val home = Files.createTempDirectory("sarim-desktop-loc-off").toFile()
    val offlinePlatform = DesktopPlatform(home = home, connectivityProbe = { false }, locationProvider = provider)
    try {
      assertNull(offlinePlatform.currentLocationOrNull())
    } finally {
      offlinePlatform.release()
    }

    // Total failure across all endpoints returns unavailable approximate status
    val deadProvider = DesktopLocationProvider(
      ipEndpoints = listOf("$base/ip1"),
      nominatimReverseTemplate = "$base/reverse?format=jsonv2&lat=%s&lon=%s",
    )
    val deadResult = deadProvider.locateApproximateAddress()
    assertNull(deadResult.coordinates)
    assertNull(deadResult.address)
    assertTrue(deadResult.isApproximate)
    assertTrue(deadResult.statusMessage.contains("Approximate location unavailable", ignoreCase = true))
  }

  @Test
  fun approximateDesktopVisitsCreateRoutePinsWithoutOverwritingCustomerGpsCluster() = runBlocking {
    val db = Room.inMemoryDatabaseBuilder<SarimDatabase>()
      .setDriver(BundledSQLiteDriver())
      .build()
    try {
      val dao = db.dao()
      val repo = SarimRepository(dao)
      val now = System.currentTimeMillis()
      dao.upsertCustomer(
        CustomerEntity(
          id = "c_rep_1",
          name = "Bannu Dealer",
          phone = "03001112233",
          address = "Main Bazar Bannu",
          isRepCustomer = true,
          locationConfirmed = false,
          createdAt = now,
          updatedAt = now,
        ),
      )

      // 3 rep sales recorded on Desktop with approximate IP location
      for (idx in 1..3) {
        val saleId = "rep_desk_$idx"
        dao.upsertSale(
          SaleTransactionEntity(
            id = saleId,
            dateEpoch = now,
            timeStr = "10:0$idx AM",
            mode = "SALE",
            customerId = "c_rep_1",
            customerName = "Bannu Dealer",
            repName = "Ali",
            storeKey = "Factory",
            quantityKg = 10.0,
            pricePerKg = 500.0,
            totalValue = 5000.0,
            paymentType = "CASH",
            amountReceived = 5000.0,
            isRepSale = true,
            createdAt = now + idx * 1000L,
            updatedAt = now + idx * 1000L,
          ),
        )
        val msg = repo.patchSaleGpsAndConfirmCustomer(saleId, 32.9910, 70.6055, isApproximate = true)
        assertNull(msg, "Approximate IP location must not auto-confirm shop GPS cluster")
      }

      val salesAfterDesktop = dao.getAllSales().filter { it.id.startsWith("rep_desk_") }
      assertEquals(3, salesAfterDesktop.size)
      assertTrue(salesAfterDesktop.all { it.latitude == 32.9910 && it.longitude == 70.6055 })
      val custAfterDesktop = dao.getAllCustomers().first { it.id == "c_rep_1" }
      assertFalse(custAfterDesktop.locationConfirmed)
      assertEquals("Main Bazar Bannu", custAfterDesktop.address)

      // 3 prior Android GPS visits (>2s old) plus a 4th current visit confirm the customer GPS cluster
      dao.upsertCustomer(
        CustomerEntity(
          id = "c_rep_gps",
          name = "Kohat Dealer",
          phone = "03009998877",
          address = "",
          isRepCustomer = true,
          locationConfirmed = false,
          createdAt = now - 90_000L,
          updatedAt = now - 90_000L,
        ),
      )
      for (idx in 1..3) {
        val pastTs = now - (4 - idx) * 20_000L
        dao.upsertSale(
          SaleTransactionEntity(
            id = "rep_mob_past_$idx",
            dateEpoch = pastTs,
            timeStr = "10:0$idx AM",
            mode = "SALE",
            customerId = "c_rep_gps",
            customerName = "Kohat Dealer",
            repName = "Ali",
            storeKey = "Factory",
            quantityKg = 5.0,
            pricePerKg = 500.0,
            totalValue = 2500.0,
            paymentType = "CASH",
            amountReceived = 2500.0,
            isRepSale = true,
            latitude = 33.5869,
            longitude = 71.4414,
            createdAt = pastTs,
            updatedAt = pastTs,
          ),
        )
      }
      val currentSaleId = "rep_mob_current"
      dao.upsertSale(
        SaleTransactionEntity(
          id = currentSaleId,
          dateEpoch = now,
          timeStr = "11:00 AM",
          mode = "SALE",
          customerId = "c_rep_gps",
          customerName = "Kohat Dealer",
          repName = "Ali",
          storeKey = "Factory",
          quantityKg = 5.0,
          pricePerKg = 500.0,
          totalValue = 2500.0,
          paymentType = "CASH",
          amountReceived = 2500.0,
          isRepSale = true,
          createdAt = now,
          updatedAt = now,
        ),
      )
      val confirmMsg = repo.patchSaleGpsAndConfirmCustomer(currentSaleId, 33.5869, 71.4414, isApproximate = false)
      assertNotNull(confirmMsg)
      val custAfterGps = dao.getAllCustomers().first { it.id == "c_rep_gps" }
      assertTrue(custAfterGps.locationConfirmed)
      assertTrue(custAfterGps.address.startsWith("GPS:"))
    } finally {
      db.close()
    }
  }

  @Test
  fun desktopRoutePinsMapAndApproximateLabelRenderInComposeScene() {
    val isHeadlessLinux = System.getProperty("os.name").orEmpty().lowercase().contains("linux") &&
      java.awt.GraphicsEnvironment.isHeadless() &&
      System.getenv("DISPLAY").isNullOrBlank() &&
      System.getenv("SARIM_FORCE_SKIKO_SCENE_TEST") != "1"
    org.junit.Assume.assumeFalse(
      "Skipping ImageComposeScene render test on headless Linux without DISPLAY (Skiko sksl_shared SIGABRT)",
      isHeadlessLinux,
    )
    DesktopFonts.install()
    SarimPlatformUiHooks.locationIsApproximate = true
    val now = System.currentTimeMillis()
    val pins = listOf(
      SaleTransactionEntity(
        id = "p1",
        dateEpoch = now,
        timeStr = "09:15 AM",
        mode = "SALE",
        customerId = "c1",
        customerName = "Dealer A",
        repName = "Zain",
        storeKey = "Factory",
        quantityKg = 20.0,
        pricePerKg = 400.0,
        totalValue = 8000.0,
        paymentType = "CASH",
        amountReceived = 8000.0,
        isRepSale = true,
        latitude = 32.9910,
        longitude = 70.6055,
        createdAt = now - 20_000L,
        updatedAt = now - 20_000L,
      ),
      SaleTransactionEntity(
        id = "p2",
        dateEpoch = now,
        timeStr = "10:30 AM",
        mode = "COLLECTION",
        customerId = "c2",
        customerName = "Dealer B",
        repName = "Zain",
        storeKey = "Factory",
        quantityKg = 0.0,
        pricePerKg = 0.0,
        totalValue = 5000.0,
        paymentType = "COLLECTION",
        amountReceived = 5000.0,
        isRepSale = true,
        latitude = 32.9960,
        longitude = 70.6110,
        createdAt = now - 10_000L,
        updatedAt = now - 10_000L,
      ),
    )

    val scene = ImageComposeScene(width = 480, height = 520, density = Density(1f)) {
      SarimTheme(themeMode = AppThemeMode.DARK, photoRenderer = SkikoPhotoRenderer) {
        val palette = LocalSarimPalette.current
        Column {
          Row {
            if (SarimPlatformUiHooks.locationIsApproximate) {
              SarimChip("Approximate (IP)", palette.amber)
            }
            SarimChip("${pins.size}/${pins.size} GPS", palette.green)
          }
          SarimPlatformUiHooks.repMapCard(pins, pins.size, now, pins.last().id, false) {}
        }
      }
    }
    try {
      val image = scene.render(0L)
      assertTrue(image.width == 480 && image.height == 520)
      val texts = collectSemanticsText(scene)
      assertTrue(texts.any { it.contains("Approximate (IP)") }, "Expected 'Approximate (IP)' label in Compose semantics, got: $texts")
      assertTrue(texts.any { it.contains("2/2 GPS") }, "Expected route pin count badge, got: $texts")
      assertTrue(texts.any { it.contains("OpenStreetMap") })
    } finally {
      scene.close()
    }
  }

  private fun collectSemanticsText(scene: ImageComposeScene): List<String> {
    val result = mutableListOf<String>()
    fun walk(node: androidx.compose.ui.semantics.SemanticsNode) {
      node.config.getOrNull(SemanticsProperties.Text)?.forEach { result += it.text }
      node.children.forEach(::walk)
    }
    scene.semanticsOwners.forEach { sem ->
      sem.unmergedRootSemanticsNode.let(::walk)
    }
    return result
  }
}
