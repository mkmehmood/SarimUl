package com.example.util

import com.example.data.model.HapticIntensity
import com.example.data.model.SoundIntensity
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** What happened, in the web app's words (`dialogFeedback(kind, tone)` in modules/feedback.js). */
enum class FeedbackKind { OPEN, CONFIRM, CANCEL, SELECT, REJECT, TOGGLE_ON, TOGGLE_OFF, TAP }

enum class FeedbackTone { PRIMARY, SUCCESS, WARNING, DANGER, ERROR }

enum class HapticImpact { LIGHT, MEDIUM, HEAVY }

/** One vibration: how hard (impact) and for how long. */
data class HapticSpec(val impact: HapticImpact, val vibeMs: Int)

/** One note of a cue; [durSec] in seconds. */
data class SoundNote(val freqHz: Int, val durSec: Double)

enum class SoundWave { SINE, TRIANGLE }

/** Loudness and colour of a sound level; [partial] adds the octave above, for the resonant levels. */
data class SoundProfile(val gain: Double, val wave: SoundWave, val partial: Double)

/**
 * The web app's haptic and sound cues, ported unchanged: the same pulses, the same notes, the same four
 * strengths. Pure data and arithmetic so it is shared by Android, desktop and the tests.
 */
object SarimFeedbackSpecs {
  const val MIN_GAP_MS = 60L
  const val HAPTIC_COOLDOWN_MS = 150L
  private const val MIN_PULSE_MS = 30

  private fun h(i: HapticImpact, ms: Int) = HapticSpec(i, ms)

  fun haptic(kind: FeedbackKind, tone: FeedbackTone = FeedbackTone.PRIMARY): HapticSpec = when (kind) {
    FeedbackKind.OPEN -> when (tone) {
      FeedbackTone.PRIMARY -> h(HapticImpact.LIGHT, 40)
      FeedbackTone.SUCCESS -> h(HapticImpact.LIGHT, 45)
      FeedbackTone.WARNING -> h(HapticImpact.MEDIUM, 55)
      FeedbackTone.DANGER -> h(HapticImpact.HEAVY, 65)
      FeedbackTone.ERROR -> h(HapticImpact.HEAVY, 80)
    }
    FeedbackKind.CONFIRM -> when (tone) {
      FeedbackTone.PRIMARY -> h(HapticImpact.LIGHT, 40)
      FeedbackTone.SUCCESS -> h(HapticImpact.LIGHT, 40)
      FeedbackTone.WARNING -> h(HapticImpact.MEDIUM, 50)
      FeedbackTone.DANGER -> h(HapticImpact.HEAVY, 90)
      FeedbackTone.ERROR -> h(HapticImpact.MEDIUM, 50)
    }
    FeedbackKind.CANCEL -> h(HapticImpact.LIGHT, 30)
    FeedbackKind.SELECT -> h(HapticImpact.LIGHT, 35)
    FeedbackKind.REJECT -> h(HapticImpact.HEAVY, 80)
    FeedbackKind.TOGGLE_ON -> h(HapticImpact.MEDIUM, 45)
    FeedbackKind.TOGGLE_OFF -> h(HapticImpact.LIGHT, 30)
    FeedbackKind.TAP -> h(HapticImpact.LIGHT, 30)
  }

  /** Notes for a cue, or null when the cue is silent (a plain tap only vibrates, like the web). */
  fun sound(kind: FeedbackKind, tone: FeedbackTone = FeedbackTone.PRIMARY): List<SoundNote>? {
    fun n(f: Int, d: Double) = listOf(SoundNote(f, d))
    return when (kind) {
      FeedbackKind.OPEN -> when (tone) {
        FeedbackTone.PRIMARY -> n(660, 0.09)
        FeedbackTone.SUCCESS -> n(784, 0.11)
        FeedbackTone.WARNING -> n(466, 0.11)
        FeedbackTone.DANGER -> n(392, 0.12)
        FeedbackTone.ERROR -> n(330, 0.14)
      }
      FeedbackKind.CONFIRM -> when (tone) {
        FeedbackTone.PRIMARY -> n(880, 0.08)
        FeedbackTone.SUCCESS -> n(880, 0.08)
        FeedbackTone.WARNING -> n(740, 0.08)
        FeedbackTone.DANGER -> n(392, 0.10)
        FeedbackTone.ERROR -> n(740, 0.08)
      }
      FeedbackKind.CANCEL -> n(494, 0.07)
      FeedbackKind.SELECT -> n(740, 0.06)
      FeedbackKind.REJECT -> n(311, 0.12)
      FeedbackKind.TOGGLE_ON -> n(880, 0.09)
      FeedbackKind.TOGGLE_OFF -> n(587, 0.09)
      FeedbackKind.TAP -> null
    }
  }

  fun tone(dialogTone: DialogTone): FeedbackTone = when (dialogTone) {
    DialogTone.CONFIRM -> FeedbackTone.PRIMARY
    DialogTone.PERMANENT -> FeedbackTone.DANGER
    DialogTone.WARNING -> FeedbackTone.WARNING
    DialogTone.ERROR -> FeedbackTone.ERROR
    DialogTone.SUCCESS -> FeedbackTone.SUCCESS
  }

  /** Web `scaleHaptic`: the person's strength setting applied to a cue. Null means no vibration. */
  fun scaleHaptic(spec: HapticSpec, level: HapticIntensity): HapticSpec? = when (level) {
    HapticIntensity.DISABLED -> null
    HapticIntensity.LIGHT -> HapticSpec(HapticImpact.LIGHT, MIN_PULSE_MS)
    HapticIntensity.MEDIUM -> spec
    HapticIntensity.STRONG -> HapticSpec(bump(spec.impact), scalePulse(spec.vibeMs, 1.6))
    HapticIntensity.EXTREME -> HapticSpec(HapticImpact.HEAVY, scalePulse(spec.vibeMs, 2.2))
  }

  private fun bump(i: HapticImpact): HapticImpact = HapticImpact.entries[(i.ordinal + 1).coerceAtMost(HapticImpact.entries.size - 1)]
  private fun scalePulse(ms: Int, factor: Double): Int = (ms * factor).roundToInt().coerceAtLeast(MIN_PULSE_MS)

  /** Web `SOUND_PROFILES`. Null when muted. */
  fun profile(level: SoundIntensity): SoundProfile? = when (level) {
    SoundIntensity.MUTED -> null
    SoundIntensity.SOFT -> SoundProfile(0.10, SoundWave.SINE, 0.0)
    SoundIntensity.STANDARD -> SoundProfile(0.28, SoundWave.TRIANGLE, 0.0)
    SoundIntensity.LOUD -> SoundProfile(0.50, SoundWave.TRIANGLE, 0.18)
    SoundIntensity.EXTREME -> SoundProfile(0.70, SoundWave.TRIANGLE, 0.25)
  }

  /** Gap the web leaves between the notes of one cue. */
  private const val NOTE_GAP_SEC = 0.03
  private const val ATTACK_SEC = 0.008
  private const val FLOOR = 0.0001

  /**
   * Draws a cue as 16-bit mono sound, the way the web's oscillator does: a quick rise over 8 ms, then a
   * smooth fall to silence over the rest of the note.
   */
  fun renderPcm(notes: List<SoundNote>, profile: SoundProfile, sampleRate: Int = 22_050): ShortArray {
    val total = notes.sumOf { it.durSec + NOTE_GAP_SEC } - NOTE_GAP_SEC + 0.02
    val out = DoubleArray((total * sampleRate).toInt().coerceAtLeast(1))
    var startSec = 0.0
    for (note in notes) {
      val startIdx = (startSec * sampleRate).toInt()
      val len = (note.durSec * sampleRate).toInt()
      for (i in 0 until len) {
        val idx = startIdx + i
        if (idx >= out.size) break
        val t = i.toDouble() / sampleRate
        var v = wave(profile.wave, note.freqHz * t) * envelope(t, note.durSec, profile.gain)
        if (profile.partial > 0.0) v += wave(profile.wave, note.freqHz * 2 * t) * envelope(t, note.durSec, profile.partial)
        out[idx] += v
      }
      startSec += note.durSec + NOTE_GAP_SEC
    }
    return ShortArray(out.size) { (out[it].coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort() }
  }

  private fun wave(w: SoundWave, cycles: Double): Double {
    val s = sin(2 * PI * cycles)
    return if (w == SoundWave.SINE) s else 2 / PI * asin(s)
  }

  /** Exponential rise to [peak] then exponential fall, like the web's `exponentialRampToValueAtTime`. */
  private fun envelope(t: Double, dur: Double, peak: Double): Double = when {
    t < ATTACK_SEC -> FLOOR * (peak / FLOOR).pow(t / ATTACK_SEC)
    t < dur -> peak * (FLOOR / peak).pow((t - ATTACK_SEC) / (dur - ATTACK_SEC))
    else -> 0.0
  }

  /** Web `MIN_GAP_MS` and `HAPTIC_COOLDOWN_MS`: the same cue twice within 60 ms is dropped, and buzzes never closer than 150 ms. */
  class Throttle {
    private var lastKey = ""
    private var lastAt = Long.MIN_VALUE / 2
    private var lastBuzzAt = Long.MIN_VALUE / 2

    @Synchronized fun allowCue(key: String, now: Long): Boolean {
      if (key == lastKey && now - lastAt < MIN_GAP_MS) return false
      lastKey = key
      lastAt = now
      return true
    }

    @Synchronized fun allowBuzz(now: Long): Boolean {
      if (now - lastBuzzAt < HAPTIC_COOLDOWN_MS) return false
      lastBuzzAt = now
      return true
    }
  }
}
