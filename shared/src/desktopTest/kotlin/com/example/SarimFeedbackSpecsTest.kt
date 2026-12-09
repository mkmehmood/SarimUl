package com.example

import com.example.data.model.HapticIntensity
import com.example.data.model.SoundIntensity
import com.example.util.DialogTone
import com.example.util.FeedbackKind
import com.example.util.FeedbackTone
import com.example.util.HapticImpact
import com.example.util.HapticSpec
import com.example.util.SarimFeedbackSpecs as F
import com.example.util.SoundNote
import com.example.util.SoundWave
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Parity with the web app's modules/feedback.js. */
class SarimFeedbackSpecsTest {
  @Test fun hapticCuesMatchTheWebTable() {
    assertEquals(HapticSpec(HapticImpact.LIGHT, 40), F.haptic(FeedbackKind.OPEN, FeedbackTone.PRIMARY))
    assertEquals(HapticSpec(HapticImpact.HEAVY, 80), F.haptic(FeedbackKind.OPEN, FeedbackTone.ERROR))
    assertEquals(HapticSpec(HapticImpact.HEAVY, 90), F.haptic(FeedbackKind.CONFIRM, FeedbackTone.DANGER))
    assertEquals(HapticSpec(HapticImpact.MEDIUM, 45), F.haptic(FeedbackKind.TOGGLE_ON))
    assertEquals(HapticSpec(HapticImpact.LIGHT, 30), F.haptic(FeedbackKind.TOGGLE_OFF))
    assertEquals(HapticSpec(HapticImpact.HEAVY, 80), F.haptic(FeedbackKind.REJECT))
  }

  @Test fun soundCuesMatchTheWebNotesAndATapIsSilent() {
    assertEquals(listOf(SoundNote(784, 0.11)), F.sound(FeedbackKind.OPEN, FeedbackTone.SUCCESS))
    assertEquals(listOf(SoundNote(392, 0.10)), F.sound(FeedbackKind.CONFIRM, FeedbackTone.DANGER))
    assertEquals(listOf(SoundNote(311, 0.12)), F.sound(FeedbackKind.REJECT))
    assertNull(F.sound(FeedbackKind.TAP))
  }

  @Test fun strengthSettingScalesTheBuzzLikeTheWeb() {
    val base = HapticSpec(HapticImpact.LIGHT, 40)
    assertNull(F.scaleHaptic(base, HapticIntensity.DISABLED))
    assertEquals(HapticSpec(HapticImpact.LIGHT, 30), F.scaleHaptic(HapticSpec(HapticImpact.HEAVY, 90), HapticIntensity.LIGHT))
    assertEquals(base, F.scaleHaptic(base, HapticIntensity.MEDIUM))
    assertEquals(HapticSpec(HapticImpact.MEDIUM, 64), F.scaleHaptic(base, HapticIntensity.STRONG))
    assertEquals(HapticSpec(HapticImpact.HEAVY, 88), F.scaleHaptic(base, HapticIntensity.EXTREME))
    // Strong never goes past the heaviest impact.
    assertEquals(HapticImpact.HEAVY, F.scaleHaptic(HapticSpec(HapticImpact.HEAVY, 80), HapticIntensity.STRONG)!!.impact)
  }

  @Test fun soundLevelsMatchTheWebProfiles() {
    assertNull(F.profile(SoundIntensity.MUTED))
    assertEquals(0.10, F.profile(SoundIntensity.SOFT)!!.gain, 1e-9)
    assertEquals(SoundWave.SINE, F.profile(SoundIntensity.SOFT)!!.wave)
    assertEquals(0.28, F.profile(SoundIntensity.STANDARD)!!.gain, 1e-9)
    assertEquals(0.18, F.profile(SoundIntensity.LOUD)!!.partial, 1e-9)
    assertEquals(0.70, F.profile(SoundIntensity.EXTREME)!!.gain, 1e-9)
  }

  @Test fun dialogTonesMapToCueTones() {
    assertEquals(FeedbackTone.PRIMARY, F.tone(DialogTone.CONFIRM))
    assertEquals(FeedbackTone.DANGER, F.tone(DialogTone.PERMANENT))
    assertEquals(FeedbackTone.WARNING, F.tone(DialogTone.WARNING))
    assertEquals(FeedbackTone.ERROR, F.tone(DialogTone.ERROR))
    assertEquals(FeedbackTone.SUCCESS, F.tone(DialogTone.SUCCESS))
  }

  @Test fun renderedSoundHasTheRightLengthLoudnessAndEnds() {
    val notes = F.sound(FeedbackKind.OPEN, FeedbackTone.SUCCESS)!!
    val quiet = F.renderPcm(notes, F.profile(SoundIntensity.SOFT)!!)
    val loud = F.renderPcm(notes, F.profile(SoundIntensity.EXTREME)!!)
    assertEquals(quiet.size, loud.size)
    // 0.11 s note + 0.02 s tail at 22.05 kHz
    assertTrue(abs(quiet.size - (0.13 * 22_050).toInt()) <= 2)
    val peakQuiet = quiet.maxOf { abs(it.toInt()) }
    val peakLoud = loud.maxOf { abs(it.toInt()) }
    assertTrue("loud ($peakLoud) must be louder than soft ($peakQuiet)", peakLoud > peakQuiet * 3)
    assertTrue(peakLoud < Short.MAX_VALUE)
    // The note dies away: the last few samples are near silence.
    assertTrue(loud.takeLast(20).all { abs(it.toInt()) < 40 })
  }

  @Test fun twoNoteCuesLeaveTheWebGapBetweenNotes() {
    val one = F.renderPcm(listOf(SoundNote(440, 0.1)), F.profile(SoundIntensity.STANDARD)!!)
    val two = F.renderPcm(listOf(SoundNote(440, 0.1), SoundNote(660, 0.1)), F.profile(SoundIntensity.STANDARD)!!)
    assertTrue(two.size > one.size + (0.1 * 22_050).toInt())
  }

  @Test fun theSameCueTwiceWithin60msIsDroppedAndBuzzesKeep150msApart() {
    val t = F.Throttle()
    assertTrue(t.allowCue("OPEN:PRIMARY", 1_000))
    assertFalse(t.allowCue("OPEN:PRIMARY", 1_040))
    assertTrue(t.allowCue("SELECT:PRIMARY", 1_041))
    assertTrue(t.allowCue("OPEN:PRIMARY", 1_200))
    assertTrue(t.allowBuzz(5_000))
    assertFalse(t.allowBuzz(5_100))
    assertTrue(t.allowBuzz(5_160))
    assertNotNull(F.haptic(FeedbackKind.SELECT))
  }
}
