package com.example

import com.example.util.feedback.InMemorySplashQuoteStore
import com.example.util.feedback.SplashQuotes
import com.example.util.feedback.SplashQuotes.Quote
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Splash quote pool behaviour. */
class SplashQuotesTest {
  private val fallback = listOf("Built in quote one" to "Someone", "Built in quote two" to "Other")
  private fun q(id: String, text: String = "A quote that is long enough to be shown", a: String = "Author") = Quote(id, text, a)

  @Test fun usesABuiltInQuoteWhenNothingIsSaved() {
    val got = SplashQuotes.next(InMemorySplashQuoteStore(), fallback, Random(1))
    assertTrue(got in fallback)
  }

  @Test fun takesTheNextSavedQuoteAndRemovesIt() {
    val store = InMemorySplashQuoteStore()
    store.set(SplashQuotes.POOL_KEY, SplashQuotes.encodePool(listOf(q("d1", "First saved quote text here"), q("d2", "Second saved quote text here"))))
    assertEquals("First saved quote text here" to "Author", SplashQuotes.next(store, fallback))
    assertEquals(listOf("d2"), SplashQuotes.parsePool(store.get(SplashQuotes.POOL_KEY)).map { it.id })
    assertEquals("Second saved quote text here" to "Author", SplashQuotes.next(store, fallback))
    assertTrue(SplashQuotes.next(store, fallback, Random(2)) in fallback)
  }

  @Test fun onlyQuotesOfSensibleLengthAndNotSeenBeforeAreKept() {
    val (pool, seen) = SplashQuotes.accept(
      listOf(q("a"), q("b", "too short"), q("c", "x".repeat(151)), q("seen"), q("d", a = "")),
      pool = emptyList(), seen = listOf("seen"),
    )
    assertEquals(listOf("a"), pool.map { it.id })
    assertEquals(listOf("seen", "a"), seen)
  }

  @Test fun poolAndSeenListAreCapped() {
    val many = (1..80).map { q("n$it") }
    val (pool, seen) = SplashQuotes.accept(many, emptyList(), (1..480).map { "old$it" })
    assertEquals(SplashQuotes.POOL_MAX, pool.size)
    assertEquals("n80", pool.last().id)
    assertEquals(SplashQuotes.SEEN_MAX, seen.size)
  }

  @Test fun readsBothQuoteServices() {
    val d = SplashQuotes.parseDummyJson("""{"quotes":[{"id":7,"quote":"Hello there friend of mine","author":"Obi"}]}""")
    assertEquals(Quote("d7", "Hello there friend of mine", "Obi"), d.single())
    val z = SplashQuotes.parseQuotable("""[{"_id":"abc","content":"Another fine quotation here","author":"Ann"}]""")
    assertEquals(Quote("qabc", "Another fine quotation here", "Ann"), z.single())
  }

  @Test fun refillAddsQuotesOnlyWhenLowAndSurvivesBeingOffline() = runBlocking {
    val store = InMemorySplashQuoteStore()
    var calls = 0
    SplashQuotes.refillIfLow(store, Random(3)) { calls++; """{"quotes":[{"id":1,"quote":"A saved quote that is long enough","author":"Me"}]}""" }
    assertEquals(1, calls)
    assertEquals(1, SplashQuotes.parsePool(store.get(SplashQuotes.POOL_KEY)).size)
    store.set(SplashQuotes.POOL_KEY, SplashQuotes.encodePool((1..15).map { q("p$it") }))
    SplashQuotes.refillIfLow(store, Random(3)) { calls++; "" }
    assertEquals(1, calls) // pool already full enough: no request
    val offline = InMemorySplashQuoteStore()
    SplashQuotes.refillIfLow(offline) { throw java.io.IOException("offline") }
    assertTrue(SplashQuotes.parsePool(offline.get(SplashQuotes.POOL_KEY)).isEmpty())
  }
}
