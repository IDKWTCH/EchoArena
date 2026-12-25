package com.echoarena.app.hardware

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.echoarena.app.core.DistanceBand
import com.echoarena.app.core.HeartbeatPattern

class HapticHeartbeatEngine(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        vm?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    private var activeBand: DistanceBand? = null
    private var activePing: Boolean = false

    fun applyPattern(pattern: HeartbeatPattern, enabled: Boolean) {
        val v = vibrator ?: return
        if (!enabled || pattern.silent) {
            stop()
            return
        }
        val pingFlag = pattern.bpm == 15
        if (activeBand == pattern.band && activePing == pingFlag) return
        activeBand = pattern.band
        activePing = pingFlag

        val effect = if (v.hasAmplitudeControl()) {
            VibrationEffect.createWaveform(pattern.timingsMs, pattern.amplitudes, 0)
        } else {
            VibrationEffect.createWaveform(pattern.timingsMs, 0)
        }
        v.vibrate(effect)
    }

    fun playSonarPulse() {
        val v = vibrator ?: return
        v.vibrate(VibrationEffect.createOneShot(90, 210))
    }

    fun playTagConfirm() {
        val v = vibrator ?: return
        v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 120, 60, 220), intArrayOf(0, 255, 0, 255), -1))
    }

    fun stop() {
        activeBand = null
        activePing = false
        vibrator?.cancel()
    }
}
