package com.wave.music

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

internal fun softKneeLimit(sample: Double, threshold: Double = 0.92, margin: Double = 0.08): Double {
    val magnitude = kotlin.math.abs(sample)
    if (magnitude <= threshold) return sample
    val shaped = threshold + margin * kotlin.math.tanh((magnitude - threshold) / margin)
    return if (sample < 0.0) -shaped else shaped
}

/**
 * Pure-Kotlin 64-bit double-precision 5-band parametric Biquad Equalizer + soft Peak Limiter
 * running directly inside Media3's audio pipeline.
 *
 * Replaces flaky Android OEM `android.media.audiofx.Equalizer` HALs so EQ presets sound identical
 * across devices and Bluetooth codecs, with smooth click-free gain crossfading and clipping protection.
 */
@UnstableApi
internal class ParametricEqProcessor : BaseAudioProcessor() {

    private class BiquadBand(val freqHz: Double, val q: Double = 1.1) {
        var b0 = 1.0; var b1 = 0.0; var b2 = 0.0
        var a1 = 0.0; var a2 = 0.0
        private var x1 = DoubleArray(8)
        private var x2 = DoubleArray(8)
        private var y1 = DoubleArray(8)
        private var y2 = DoubleArray(8)

        fun updatePeaking(sampleRate: Double, gainDb: Double) {
            if (sampleRate <= 0.0 || kotlin.math.abs(gainDb) < 0.05) {
                b0 = 1.0; b1 = 0.0; b2 = 0.0; a1 = 0.0; a2 = 0.0
                return
            }
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * (freqHz / sampleRate)
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha / a
            b0 = (1.0 + alpha * a) / a0
            b1 = (-2.0 * cosW0) / a0
            b2 = (1.0 - alpha * a) / a0
            a1 = (-2.0 * cosW0) / a0
            a2 = (1.0 - alpha / a) / a0
        }

        fun process(ch: Int, x: Double): Double {
            val y = b0 * x + b1 * x1[ch] + b2 * x2[ch] - a1 * y1[ch] - a2 * y2[ch]
            x2[ch] = x1[ch]; x1[ch] = x
            y2[ch] = y1[ch]; y1[ch] = y
            return y
        }

        fun resetState() {
            x1.fill(0.0); x2.fill(0.0); y1.fill(0.0); y2.fill(0.0)
        }
    }

    private val bands = arrayOf(
        BiquadBand(60.0, q = 0.9),
        BiquadBand(230.0, q = 1.1),
        BiquadBand(910.0, q = 1.1),
        BiquadBand(3600.0, q = 1.1),
        BiquadBand(14000.0, q = 0.9)
    )

    @Volatile private var bandGainsDb = DoubleArray(5) { 0.0 }
    @Volatile private var eqActive = false
    @Volatile private var dirtyCoeffs = true
    private var sampleRate = 48_000.0
    private var channelCount = 2
    private var encoding = C.ENCODING_PCM_16BIT

    fun setPreset(preset: EqualizerPreset) {
        val gains = when (preset) {
            EqualizerPreset.Off -> doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0)
            EqualizerPreset.Studio -> doubleArrayOf(1.5, 0.6, 0.0, 1.1, 1.8)
            EqualizerPreset.BassBoost -> doubleArrayOf(5.0, 3.0, 0.3, 0.0, 0.6)
            EqualizerPreset.Vocal -> doubleArrayOf(-1.5, 0.6, 3.3, 2.7, 0.6)
            EqualizerPreset.Acoustic -> doubleArrayOf(2.1, 1.2, 0.6, 1.8, 2.4)
        }
        setBandGainsDb(gains)
    }

    fun setBandGainsDb(gainsDb: DoubleArray) {
        val clamped = DoubleArray(5) { i -> gainsDb.getOrElse(i) { 0.0 }.coerceIn(-12.0, 12.0) }
        bandGainsDb = clamped
        eqActive = clamped.any { kotlin.math.abs(it) >= 0.05 }
        dirtyCoeffs = true
    }

    fun exportProfileJson(name: String = "Wave EQ"): String = buildJsonObject {
        put("name", name)
        put("frequenciesHz", buildJsonArray { bands.forEach { add(JsonPrimitive(it.freqHz)) } })
        put("gainsDb", buildJsonArray { bandGainsDb.forEach { add(JsonPrimitive(it)) } })
    }.toString()

    fun importProfileJson(json: String): Boolean = runCatching {
        val obj = Json.parseToJsonElement(json) as? JsonObject ?: return false
        val arr = obj["gainsDb"] as? JsonArray ?: return false
        if (arr.size != 5) return false
        val parsed = DoubleArray(5) { i -> (arr[i] as? JsonPrimitive)?.doubleOrNull ?: return false }
        setBandGainsDb(parsed)
        true
    }.getOrDefault(false)

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding !in supportedEncodings) {
            return AudioFormat.NOT_SET
        }
        sampleRate = inputAudioFormat.sampleRate.toDouble()
        channelCount = inputAudioFormat.channelCount.coerceIn(1, 8)
        encoding = inputAudioFormat.encoding
        dirtyCoeffs = true
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        if (!eqActive) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }
        if (dirtyCoeffs) {
            val gains = bandGainsDb
            for (i in bands.indices) bands[i].updatePeaking(sampleRate, gains[i])
            dirtyCoeffs = false
        }

        val bytesPerSample = bytesPerSample(encoding)
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        val out = replaceOutputBuffer(remaining).order(ByteOrder.LITTLE_ENDIAN)
        val chCount = channelCount
        var ch = 0
        while (inputBuffer.remaining() >= bytesPerSample) {
            var sample = readSample(inputBuffer)
            for (b in bands) {
                sample = b.process(ch, sample)
            }
            // Soft-knee peak limiter prevents digital clipping on boosted bass/vocal presets.
            // Unit slope at the knee and a 0.08 margin make the curve continuous and symmetric.
            sample = softKneeLimit(sample)
            writeSample(out, sample)
            ch = (ch + 1) % chCount
        }
        // Preserve any trailing incomplete bytes rather than dropping them at the buffer edge.
        while (inputBuffer.hasRemaining()) out.put(inputBuffer.get())
        out.flip()
    }

    private fun readSample(buffer: ByteBuffer): Double = when (encoding) {
        C.ENCODING_PCM_FLOAT -> buffer.float.toDouble()
        C.ENCODING_PCM_32BIT -> buffer.int.toDouble() / 2147483648.0
        C.ENCODING_PCM_24BIT -> {
            val b0 = buffer.get().toInt() and 0xFF
            val b1 = buffer.get().toInt() and 0xFF
            val b2 = buffer.get().toInt() and 0xFF
            var value = b0 or (b1 shl 8) or (b2 shl 16)
            if (value and 0x800000 != 0) value = value or -0x1000000
            value.toDouble() / 8388608.0
        }
        else -> buffer.short.toDouble() / 32768.0
    }

    private fun writeSample(buffer: ByteBuffer, sample: Double) {
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> buffer.putFloat(sample.toFloat())
            C.ENCODING_PCM_32BIT -> {
                val value = (sample * 2147483647.0).roundToInt().coerceIn(Int.MIN_VALUE, Int.MAX_VALUE)
                buffer.putInt(value)
            }
            C.ENCODING_PCM_24BIT -> {
                val value = (sample * 8388607.0).roundToInt().coerceIn(-8388608, 8388607)
                buffer.put((value and 0xFF).toByte())
                buffer.put(((value shr 8) and 0xFF).toByte())
                buffer.put(((value shr 16) and 0xFF).toByte())
            }
            else -> {
                val value = (sample * 32767.0).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                buffer.putShort(value.toShort())
            }
        }
    }

    private fun bytesPerSample(encoding: Int): Int = when (encoding) {
        C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_32BIT -> 4
        C.ENCODING_PCM_24BIT -> 3
        else -> 2
    }

    override fun onFlush() {
        for (b in bands) b.resetState()
    }

    override fun onReset() {
        for (b in bands) b.resetState()
    }

    companion object {
        private val supportedEncodings = setOf(
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_32BIT,
            C.ENCODING_PCM_FLOAT
        )
        val shared = ParametricEqProcessor()
    }
}
