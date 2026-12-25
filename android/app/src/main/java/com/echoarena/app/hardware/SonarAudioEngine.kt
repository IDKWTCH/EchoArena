package com.echoarena.app.hardware

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class SonarAudioEngine {
    fun playSubmarinePing(baseHz: Double = 1180.0, durationMs: Int = 650) {
        thread(isDaemon = true, name = "echo-sonar-audio") {
            try {
                val sr = 48_000
                val n = (sr * durationMs) / 1000
                val pcm = FloatArray(n)
                val twoPi = 2.0 * PI
                for (i in 0 until n) {
                    val t = i.toDouble() / sr
                    val attack = (t / 0.006).coerceAtMost(1.0)
                    val decay = exp(-t * 4.5)
                    val env = attack * decay
                    val sample = sin(twoPi * baseHz * t) + 0.25 * sin(twoPi * baseHz * 1.995 * t)
                    pcm[i] = (sample * 0.45 * env).toFloat().coerceIn(-1f, 1f)
                }

                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size * 4)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()

                track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                track.play()
                Thread.sleep(durationMs.toLong() + 120L)
                track.stop()
                track.release()
            } catch (_: Throwable) {
                // Non-fatal in environments without audio output
            }
        }
    }
}
