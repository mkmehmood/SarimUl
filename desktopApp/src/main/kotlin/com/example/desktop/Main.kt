package com.example.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.example.data.local.DesktopDatabase
import com.example.data.local.SarimDao
import com.example.data.repository.SarimLinkEngine
import com.example.ui.theme.DarkAmber
import com.example.ui.theme.DarkBackground
import com.example.ui.theme.DarkBorder
import com.example.ui.theme.DarkEmerald
import com.example.ui.theme.DarkGreen
import com.example.ui.theme.DarkSurface
import com.example.ui.theme.DarkTextMuted
import com.example.ui.theme.DarkTextPrimary
import com.example.util.SarimFormat
import kotlinx.coroutines.flow.combine

fun main() = application {
  val db = remember { DesktopDatabase.getInstance() }
  Window(
    onCloseRequest = ::exitApplication,
    title = "Sarim — Gull & Zubair",
    state = rememberWindowState(width = 1100.dp, height = 760.dp),
  ) {
    MaterialTheme(
      colorScheme = darkColorScheme(
        background = DarkBackground, surface = DarkSurface, primary = DarkGreen,
        onBackground = DarkTextPrimary, onSurface = DarkTextPrimary, outline = DarkBorder,
      ),
    ) {
      OverviewScreen(db.dao())
    }
  }
}

private data class CustomerRow(val name: String, val outstanding: Double)

private data class OverviewData(
  val netCash: Double = 0.0,
  val credits: Double = 0.0,
  val salesCount: Int = 0,
  val customers: List<CustomerRow> = emptyList(),
)

/** Desktop overview built on the shared Room database and SarimLinkEngine (same numbers as Android). */
@Composable
private fun OverviewScreen(dao: SarimDao) {
  val flow = remember(dao) {
    combine(
      dao.observeSales(),
      dao.observeSettlements(),
      dao.observePaymentTransactions(),
      dao.observeProductionEntries(),
      dao.observeCustomers(),
    ) { sales, settlements, payments, productions, customers ->
      val live = sales.filter { !it.isDeleted }
      val cash = SarimLinkEngine.computeCashInHandBreakdown(live, settlements, payments, productions = productions)
      val credits = SarimLinkEngine.computeOutstandingCredits(live, settlements)
      OverviewData(
        netCash = cash.netCash,
        credits = credits.total,
        salesCount = live.size,
        customers = customers
          .map { CustomerRow(it.name, SarimLinkEngine.partyOutstanding(it.name, live, settlements = settlements)) }
          .sortedByDescending { it.outstanding },
      )
    }
  }
  val data by flow.collectAsState(OverviewData())

  Column(Modifier.fillMaxSize().background(DarkBackground).padding(24.dp)) {
    Text("Overview", color = DarkTextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    Text(
      "Database: ${DesktopDatabase.defaultFile().absolutePath}",
      color = DarkTextMuted, fontSize = 12.sp,
    )
    Spacer(Modifier.height(18.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      StatCard("Cash in hand", SarimFormat.formatRs(data.netCash), DarkGreen, Modifier.weight(1f))
      StatCard("Outstanding credits", SarimFormat.formatRs(data.credits), DarkAmber, Modifier.weight(1f))
      StatCard("Sales records", data.salesCount.toString(), DarkEmerald, Modifier.weight(1f))
    }
    Spacer(Modifier.height(22.dp))
    Text("Customers", color = DarkTextPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(8.dp))
    if (data.customers.isEmpty()) {
      Text("No customers yet.", color = DarkTextMuted)
    } else {
      LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(data.customers) { c ->
          Row(
            Modifier.fillMaxWidth().background(DarkSurface, RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(c.name, color = DarkTextPrimary)
            Text(
              SarimFormat.formatRs(c.outstanding),
              color = if (c.outstanding > 0.005) DarkAmber else DarkEmerald,
              fontWeight = FontWeight.SemiBold,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun StatCard(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
  Box(
    modifier
      .background(DarkSurface, RoundedCornerShape(14.dp))
      .border(1.dp, DarkBorder, RoundedCornerShape(14.dp))
      .padding(16.dp),
  ) {
    Column {
      Text(label, color = DarkTextMuted, fontSize = 12.sp)
      Spacer(Modifier.height(6.dp))
      Text(value, color = accent, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
  }
}
