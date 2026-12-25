package com.example

import com.example.data.repository.zakat.SarimZakatEngine
import com.example.data.repository.zakat.ZakatConfig
import com.example.data.repository.zakat.ZakatCustomCategory
import com.example.data.repository.zakat.ZakatCustomItem
import com.example.data.repository.zakat.ZakatEligibilityStatus
import com.example.data.repository.zakat.ZakatHawlCalendar
import com.example.data.repository.zakat.ZakatNisabStandard
import com.example.data.repository.zakat.ZakatPriceUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Independent hand-calculated checks of the Hanafi rules the calculator must follow:
 * Nisab = 52.5 tola (612.36 g) silver or 7.5 tola (87.48 g) gold, 2.5% lunar / 2.577% solar, debts deducted from
 * wealth, Nisab compared against NET wealth, and zakat never negative. Wealth is entered as custom items so the
 * numbers below can be verified without any business data.
 */
class SarimZakatRulesVerificationTest {
  // Silver Rs 3,000 per tola -> Nisab = 52.5 x 3,000 = Rs 157,500
  private fun cfg(vararg items: ZakatCustomItem, build: (ZakatConfig) -> ZakatConfig = { it }) = build(
    ZakatConfig(
      nisabStandard = ZakatNisabStandard.SILVER,
      priceUnit = ZakatPriceUnit.PER_TOLA,
      silverRate = 3_000.0,
      customItems = items.toList(),
    )
  )

  private fun asset(amount: Double, enabled: Boolean = true, cat: ZakatCustomCategory = ZakatCustomCategory.CASH_SAVINGS) =
    ZakatCustomItem(id = "a_$amount", title = "asset", category = cat, amount = amount, enabled = enabled)

  private fun debt(amount: Double) =
    ZakatCustomItem(id = "d_$amount", title = "debt", category = ZakatCustomCategory.DEBT_LIABILITY, amount = amount)

  private fun run(c: ZakatConfig) = SarimZakatEngine.compute(snapshot = null, config = c)

  @Test
  fun nisabConstantsMatchHanafiStandard() {
    assertEquals(52.5, ZakatNisabStandard.SILVER.tolas, 1e-9)
    assertEquals(612.36, ZakatNisabStandard.SILVER.grams, 1e-9)
    assertEquals(7.5, ZakatNisabStandard.GOLD.tolas, 1e-9)
    assertEquals(87.48, ZakatNisabStandard.GOLD.grams, 1e-9)
    assertEquals(11.664, ZakatPriceUnit.PER_TOLA.gramsPerUnit, 1e-9)
    // 52.5 tola x 11.664 g = 612.36 g and 7.5 tola x 11.664 g = 87.48 g
    assertEquals(612.36, 52.5 * 11.664, 1e-9)
    assertEquals(87.48, 7.5 * 11.664, 1e-9)
    assertEquals(2.5, ZakatHawlCalendar.LUNAR.ratePercent, 1e-9)
    assertEquals(2.577, ZakatHawlCalendar.SOLAR.ratePercent, 1e-9)
  }

  @Test
  fun lunarYearIsTwoAndAHalfPercentOfNetWealth() {
    val s = run(cfg(asset(1_000_000.0)))
    assertEquals(157_500.0, s.nisabThreshold, 0.001)
    assertEquals(ZakatEligibilityStatus.ZAKAT_DUE, s.status)
    assertEquals(25_000.0, s.grossZakatDue, 0.001)
    assertEquals(25_000.0, s.remainingZakatPayable, 0.001)
  }

  @Test
  fun solarYearUsesTwoPointFiveSevenSevenPercent() {
    val s = run(cfg(asset(1_000_000.0)) { it.copy(hawlCalendar = ZakatHawlCalendar.SOLAR) })
    assertEquals(25_770.0, s.grossZakatDue, 0.001)
  }

  @Test
  fun zakatIsDueExactlyAtNisabAndNotOneRupeeBelow() {
    val at = run(cfg(asset(157_500.0)))
    assertEquals(ZakatEligibilityStatus.ZAKAT_DUE, at.status)
    assertEquals(3_937.5, at.grossZakatDue, 0.001)
    val below = run(cfg(asset(157_499.0)))
    assertEquals(ZakatEligibilityStatus.BELOW_NISAB, below.status)
    assertEquals(0.0, below.grossZakatDue, 0.0)
    assertEquals(0.0, below.remainingZakatPayable, 0.0)
  }

  @Test
  fun debtsAreDeductedBeforeComparingWithNisab() {
    // 1,000,000 - 900,000 = 100,000 net, below the 157,500 Nisab -> nothing due
    val below = run(cfg(asset(1_000_000.0), debt(900_000.0)))
    assertEquals(100_000.0, below.netZakatableWealth, 0.001)
    assertEquals(ZakatEligibilityStatus.BELOW_NISAB, below.status)
    assertEquals(0.0, below.grossZakatDue, 0.0)
    // 1,000,000 - 200,000 = 800,000 net -> 2.5% = 20,000
    val due = run(cfg(asset(1_000_000.0), debt(200_000.0)))
    assertEquals(800_000.0, due.netZakatableWealth, 0.001)
    assertEquals(20_000.0, due.grossZakatDue, 0.001)
  }

  @Test
  fun debtsGreaterThanAssetsNeverCreateNegativeZakat() {
    val s = run(cfg(asset(100_000.0), debt(500_000.0)))
    assertEquals(0.0, s.netZakatableWealth, 0.0)
    assertEquals(0.0, s.grossZakatDue, 0.0)
    assertTrue(s.remainingZakatPayable >= 0.0)
  }

  @Test
  fun disabledAndZeroItemsAreIgnored() {
    val s = run(cfg(asset(1_000_000.0), asset(500_000.0, enabled = false), asset(0.0)))
    assertEquals(1_000_000.0, s.netZakatableWealth, 0.001)
    assertEquals(25_000.0, s.grossZakatDue, 0.001)
  }

  @Test
  fun doubtfulDebtIsExcludedFromTheBase() {
    val s = run(cfg(asset(1_000_000.0)) { it.copy(doubtfulDebtDeduction = 200_000.0) })
    assertEquals(800_000.0, s.netZakatableWealth, 0.001)
    assertEquals(20_000.0, s.grossZakatDue, 0.001)
  }

  @Test
  fun advanceZakatPaidReducesWhatRemainsButNeverBelowZero() {
    val part = run(cfg(asset(1_000_000.0)) { it.copy(zakatAlreadyPaid = 10_000.0) })
    assertEquals(25_000.0, part.grossZakatDue, 0.001)
    assertEquals(15_000.0, part.remainingZakatPayable, 0.001)
    val over = run(cfg(asset(1_000_000.0)) { it.copy(zakatAlreadyPaid = 30_000.0) })
    assertEquals(0.0, over.remainingZakatPayable, 0.0)
  }

  @Test
  fun goldNisabIsSevenAndAHalfTolaOfGold() {
    // Gold Rs 300,000 per tola -> Nisab = 7.5 x 300,000 = 2,250,000
    val s = run(cfg(asset(1_000_000.0)) { it.copy(nisabStandard = ZakatNisabStandard.GOLD, goldRate = 300_000.0) })
    assertEquals(2_250_000.0, s.nisabThreshold, 0.001)
    assertEquals(ZakatEligibilityStatus.BELOW_NISAB, s.status)
  }

  @Test
  fun perGramAndPerTolaGiveTheSameNisabWithinRounding() {
    val tola = cfg(asset(1.0))
    val gram = SarimZakatEngine.convertConfigUnit(tola, ZakatPriceUnit.PER_GRAM)
    val nisabTola = SarimZakatEngine.computeNisabThreshold(tola)
    val nisabGram = SarimZakatEngine.computeNisabThreshold(gram)
    // The per-gram rate is rounded to 2 decimals, so allow at most half a paisa x 612.36 g (about Rs 3)
    assertEquals(nisabTola, nisabGram, 3.1)
  }

  @Test
  fun missingNisabRateNeverClaimsZakatIsDue() {
    val s = run(ZakatConfig(silverRate = 0.0, customItems = listOf(asset(1_000_000.0))))
    assertEquals(ZakatEligibilityStatus.RATE_REQUIRED, s.status)
    assertEquals(0.0, s.grossZakatDue, 0.0)
  }
}
