package dev.ossavemu.backlog.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dev.ossavemu.backlog.core.RING_MILLIS
import kotlin.math.ceil

/**
 * Plays the app's own chime (res/raw/chime: a short original phrase in the Japanese In scale on D, voiced as a laser-like FM synth) on the
 * alarm stream, with firm vibration pulses, and stops at [RING_MILLIS]. An alarm the user cannot
 * hear is useless, so a too-low alarm volume is raised for the ring and restored right after.
 */
object Ringer {
    /** Off/on pairs in ms filling the 5 s: long, firm pulses that read as an alarm in a pocket. */
    private val TIMINGS = longArrayOf(0, 450, 200, 450, 200, 450, 200, 450, 200, 450, 200, 450, 200, 450, 200, 450)
    private val AMPLITUDES = IntArray(TIMINGS.size) { i -> if (i % 2 == 1) 255 else 0 }

    /** The ring plays at least at this share of the alarm stream's maximum. */
    private const val MIN_VOLUME_SHARE = 0.85

    fun ring(context: Context, onDone: () -> Unit) {
        val audio = context.getSystemService(AudioManager::class.java)
        val before = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        val floor = ceil(audio.getStreamMaxVolume(AudioManager.STREAM_ALARM) * MIN_VOLUME_SHARE).toInt()
        val raised = before < floor && runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, floor, 0) }.isSuccess

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val player = MediaPlayer.create(context, R.raw.chime, attrs, audio.generateAudioSessionId())?.apply { start() }
        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            context.getSystemService(Vibrator::class.java)
        }
        val effect = if (vibrator.hasAmplitudeControl()) {
            VibrationEffect.createWaveform(TIMINGS, AMPLITUDES, -1)
        } else {
            VibrationEffect.createWaveform(TIMINGS, -1)
        }
        // Alarm usage: the vibration goes through even when the phone is set to silent.
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            vibrator.vibrate(effect)
        }
        Handler(Looper.getMainLooper()).postDelayed({
            player?.run {
                if (isPlaying) stop()
                release()
            }
            vibrator.cancel()
            if (raised) runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, before, 0) }
            onDone()
        }, RING_MILLIS)
    }
}
