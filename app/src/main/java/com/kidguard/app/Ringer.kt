package com.kidguard.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kidguard.core.RingMode

/**
 * 알람 울리기 (폰 찾기). 정한 초 동안 소리·진동으로 알리고, [stop] 이나 시간이 지나면 멈춘다.
 * 소리는 알람 음량(최대)으로 울려서 무음·진동 모드여도 들린다.
 */
object Ringer {
    private val main = Handler(Looper.getMainLooper())
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var savedVolume: Int? = null
    @Volatile var ringingUntil = 0L
        private set
    private val stopper = Runnable { stopNow() }

    val isRinging get() = System.currentTimeMillis() < ringingUntil

    fun start(context: Context, seconds: Int, mode: RingMode): String {
        val app = context.applicationContext
        main.post {
            stopNow()
            if (mode.sound) playSound(app)
            if (mode.vibrate) vibrate(app)
            ringingUntil = System.currentTimeMillis() + seconds * 1000L
            main.postDelayed(stopper, seconds * 1000L)
        }
        return "${seconds}초 동안 ${mode.label}으로 알립니다. 멈추려면 '알람 멈추기'"
    }

    fun stop(): String {
        val was = isRinging
        main.post { stopNow() }
        return if (was) "알람을 멈췄습니다" else "울리고 있는 알람이 없습니다"
    }

    private fun playSound(context: Context) {
        val audio = context.getSystemService(AudioManager::class.java)
        savedVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        ringtone = RingtoneManager.getRingtone(context, uri)?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            isLooping = true // 짧은 알람음도 정한 시간 동안 계속
            play()
        }
        volumeContext = context
    }

    private var volumeContext: Context? = null

    private fun vibrate(context: Context) {
        val v = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
        if (v == null || !v.hasVibrator()) return
        val effect = VibrationEffect.createWaveform(longArrayOf(0, 800, 400), 0) // 0.8초 울림, 0.4초 쉼 반복
        if (Build.VERSION.SDK_INT >= 33) v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        else @Suppress("DEPRECATION") v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        vibrator = v
    }

    private fun stopNow() {
        main.removeCallbacks(stopper)
        ringtone?.stop(); ringtone = null
        vibrator?.cancel(); vibrator = null
        savedVolume?.let { vol ->
            volumeContext?.getSystemService(AudioManager::class.java)?.setStreamVolume(AudioManager.STREAM_ALARM, vol, 0)
        }
        savedVolume = null; volumeContext = null
        ringingUntil = 0
    }
}
