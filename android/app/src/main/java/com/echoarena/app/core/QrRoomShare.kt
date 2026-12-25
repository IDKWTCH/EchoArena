package com.echoarena.app.core

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.echoarena.app.service.MatchConfig
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.net.URLEncoder
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Offline room URI encoder/decoder and QR Bitmap generator.
 * Uses `echoarena://room?...` so players can scan with the system camera with zero CAMERA permission.
 */
object QrRoomShare {
    fun buildRoomUri(config: MatchConfig): String {
        val encForfeit = URLEncoder.encode(config.forfeitText.take(80), StandardCharsets.UTF_8.name())
        return buildString {
            append("echoarena://room")
            append("?pin=").append(config.pin.filter { it.isDigit() }.padStart(4, '0').takeLast(4))
            append("&env=").append(config.environment.name)
            append("&mode=").append(config.mode.name)
            append("&sens=").append(config.noiseSensitivity)
            append("&cd=").append(config.pingCooldownSec)
            append("&dur=").append(config.matchDurationSec)
            append("&audio=").append(if (config.audioPingEnabled) "1" else "0")
            append("&forfeit=").append(encForfeit)
        }
    }

    /** Pure-JVM parser usable in unit tests without Android Uri mocks. */
    fun parseRoomInput(input: String, current: MatchConfig): MatchConfig? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        // Allow plain 4-digit PIN entry too
        if (trimmed.length == 4 && trimmed.all { it.isDigit() }) {
            return current.copy(pin = trimmed)
        }
        val qIdx = trimmed.indexOf('?')
        if (!trimmed.startsWith("echoarena://room") || qIdx == -1) return null
        val params = trimmed.substring(qIdx + 1)
            .split('&')
            .mapNotNull { pair ->
                val eq = pair.indexOf('=')
                if (eq <= 0) null else pair.substring(0, eq) to pair.substring(eq + 1)
            }
            .toMap()

        val pin = params["pin"]?.filter { it.isDigit() }?.takeIf { it.length == 4 } ?: return null
        val env = params["env"]?.let { runCatching { EnvironmentPreset.valueOf(it) }.getOrNull() } ?: current.environment
        val mode = params["mode"]?.let { runCatching { GameMode.valueOf(it) }.getOrNull() } ?: current.mode
        val sens = params["sens"]?.toDoubleOrNull()?.coerceIn(0.5, 2.0) ?: current.noiseSensitivity
        val cd = params["cd"]?.toIntOrNull()?.coerceIn(5, 60) ?: current.pingCooldownSec
        val dur = params["dur"]?.toIntOrNull()?.coerceIn(60, 1200) ?: current.matchDurationSec
        val audio = params["audio"]?.let { it != "0" } ?: current.audioPingEnabled
        val forfeit = params["forfeit"]?.let {
            runCatching { URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }.getOrNull()
        } ?: current.forfeitText

        return current.copy(
            pin = pin,
            environment = env,
            mode = mode,
            noiseSensitivity = sens,
            pingCooldownSec = cd,
            matchDurationSec = dur,
            audioPingEnabled = audio,
            forfeitText = forfeit
        )
    }

    fun parseAndroidUri(uri: Uri?, current: MatchConfig): MatchConfig? =
        uri?.toString()?.let { parseRoomInput(it, current) }

    fun generateQrBitmap(content: String, sizePx: Int = 512): Bitmap? {
        return try {
            val hints = mapOf(
                EncodeHintType.MARGIN to 2,
                EncodeHintType.CHARACTER_SET to "UTF-8"
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val pixels = IntArray(sizePx * sizePx)
            val fg = Color.parseColor("#1FE4D4")
            val bg = Color.BLACK
            for (y in 0 until sizePx) {
                val offset = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[offset + x] = if (matrix.get(x, y)) fg else bg
                }
            }
            Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            null
        }
    }
}
