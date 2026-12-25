package com.example.platform

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.data.model.HapticIntensity
import com.example.data.model.SoundIntensity
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import com.example.util.feedback.FeedbackKind
import com.example.util.feedback.FeedbackTone
import com.example.util.feedback.HapticImpact
import com.example.util.feedback.HapticSpec
import com.example.util.feedback.SarimFeedbackSpecs
import com.example.util.feedback.SoundNote
import com.example.util.feedback.SoundProfile

/**
 * Vibration and sound for taps, toggles and dialogs: haptic and sound cues with the person's
 * Haptic and Sound strength settings applied. Sounds are played at
 * the phone's touch-sound volume; they never block the screen.
 */
class FeedbackManager(private val context: Context) {
  @Volatile private var hapticIntensity: HapticIntensity = HapticIntensity.MEDIUM
  @Volatile private var soundIntensity: SoundIntensity = SoundIntensity.STANDARD
  private val throttle = SarimFeedbackSpecs.Throttle()
  private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "sarim-feedback").apply { isDaemon = true } }
  private val pcmCache = ConcurrentHashMap<String, ShortArray>()

  private val vibrator: Vibrator? by lazy {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
      @Suppress("DEPRECATION")
      context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
  }

  fun updateSettings(haptic: HapticIntensity, sound: SoundIntensity) {
    hapticIntensity = haptic
    soundIntensity = sound
  }

  fun release() {
    pcmCache.clear()
  }

  /** A light buzz only. */
  fun performTapFeedback() = perform(FeedbackKind.TAP, FeedbackTone.PRIMARY)

  /** The vibration and sound of one cue. Safe to call from the UI thread. */
  fun perform(kind: FeedbackKind, tone: FeedbackTone = FeedbackTone.PRIMARY) {
    try {
      val now = System.currentTimeMillis()
      if (kind != FeedbackKind.TAP && !throttle.allowCue("$kind:$tone", now)) return
      if (hapticIntensity != HapticIntensity.DISABLED && throttle.allowBuzz(now)) {
        SarimFeedbackSpecs.scaleHaptic(SarimFeedbackSpecs.haptic(kind, tone), hapticIntensity)?.let { vibrate(it) }
      }
      val profile = SarimFeedbackSpecs.profile(soundIntensity)
      val notes = SarimFeedbackSpecs.sound(kind, tone)
      if (profile != null && notes != null) play(notes, profile, "$kind:$tone:${soundIntensity.name}")
    } catch (_: Exception) {
      // Feedback is a nicety; it must never break a tap.
    }
  }

  private fun vibrate(spec: HapticSpec): Boolean {
    val v = vibrator ?: return false
    if (!v.hasVibrator()) return false
    val amplitude = when (spec.impact) {
      HapticImpact.LIGHT -> 90
      HapticImpact.MEDIUM -> 170
      HapticImpact.HEAVY -> 255
    }
    val effect = if (v.hasAmplitudeControl()) VibrationEffect.createOneShot(spec.vibeMs.toLong(), amplitude)
    else VibrationEffect.createOneShot(spec.vibeMs.toLong(), VibrationEffect.DEFAULT_AMPLITUDE)
    v.vibrate(effect)
    return true
  }

  private fun play(notes: List<SoundNote>, profile: SoundProfile, key: String) {
    worker.execute {
      try {
        val pcm = pcmCache.getOrPut(key) { SarimFeedbackSpecs.renderPcm(notes, profile, SAMPLE_RATE) }
        val track = AudioTrack.Builder()
          .setAudioAttributes(
            AudioAttributes.Builder()
              .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
              .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
              .build(),
          )
          .setAudioFormat(
            AudioFormat.Builder()
              .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
              .setSampleRate(SAMPLE_RATE)
              .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
              .build(),
          )
          .setBufferSizeInBytes(pcm.size * 2)
          .setTransferMode(AudioTrack.MODE_STATIC)
          .build()
        track.write(pcm, 0, pcm.size)
        track.setNotificationMarkerPosition(pcm.size)
        track.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
          override fun onMarkerReached(t: AudioTrack) { runCatching { t.release() } }
          override fun onPeriodicNotification(t: AudioTrack) = Unit
        })
        track.play()
      } catch (_: Exception) {
      }
    }
  }

  /** The Settings "test" button for haptics: plays the "dialog opened, success" pulse at [intensity]. */
  fun triggerHaptic(intensity: HapticIntensity = hapticIntensity): String {
    if (intensity == HapticIntensity.DISABLED) return "Haptic feedback is disabled."
    val v = vibrator
    if (v == null || !v.hasVibrator()) return "This phone reports no vibration motor, so vibration cannot work."
    val spec = SarimFeedbackSpecs.scaleHaptic(SarimFeedbackSpecs.haptic(FeedbackKind.OPEN, FeedbackTone.SUCCESS), intensity)
      ?: return "Haptic feedback is disabled."
    return try {
      vibrate(spec)
      "Vibration sent (${intensity.label}, ${spec.vibeMs} ms). If you felt nothing, check the phone's vibration and touch feedback settings, and Do Not Disturb."
    } catch (e: Exception) {
      "Haptic test skipped: ${e.message ?: "error"}"
    }
  }

  /** The Settings "test" button for sound: plays the "dialog opened, success" note at [intensity]. */
  fun triggerSound(intensity: SoundIntensity = soundIntensity): String {
    val profile = SarimFeedbackSpecs.profile(intensity) ?: return "Sound is muted."
    val notes = SarimFeedbackSpecs.sound(FeedbackKind.OPEN, FeedbackTone.SUCCESS) ?: return "Sound is muted."
    return try {
      play(notes, profile, "test:${intensity.name}")
      "Sound played (${intensity.label}). If you heard nothing, raise the touch or media volume."
    } catch (e: Exception) {
      "Sound test skipped: ${e.message ?: "error"}"
    }
  }

  private companion object {
    const val SAMPLE_RATE = 22_050
  }
}
