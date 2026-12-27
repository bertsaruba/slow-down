package com.meditationtimer.breath

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

const val SAMPLE_RATE = 22_050

/**
 * A breath as soft band-passed noise, exactly [durationMs] long so it never needs stretching.
 * Inhale: the band rises 350 to 900 Hz and the volume swells late. Exhale: the band falls
 * 700 to 250 Hz and the volume peaks early, then fades for a long time. Both start and end at
 * zero, so there are no clicks. The bands sit lower than a real breath and a low-pass takes the
 * hiss off the top: the first version (500 to 1500 Hz, unfiltered) sounded too sharp on a phone.
 */
fun breathNoise(durationMs: Long, inhale: Boolean): ShortArray {
    val n = (durationMs * SAMPLE_RATE / 1000).toInt()
    val (fromHz, toHz) = if (inhale) 350.0 to 900.0 else 700.0 to 250.0
    val random = Random(if (inhale) 1 else 2)
    val out = DoubleArray(n)
    // Two state-variable band-pass filters in series.
    var low1 = 0.0; var band1 = 0.0
    var low2 = 0.0; var band2 = 0.0
    val damping = 0.9
    // Two one-pole low-passes after the band-pass, to round off what is left of the hiss.
    val smooth = 1 - exp(-2 * PI * 1100.0 / SAMPLE_RATE)
    var soft1 = 0.0; var soft2 = 0.0
    var peak = 1e-9
    for (i in 0 until n) {
        val u = i.toDouble() / n
        val centre = fromHz * (toHz / fromHz).pow(u)
        val f = 2 * sin(PI * centre / SAMPLE_RATE)
        val noise = random.nextDouble() * 2 - 1

        low1 += f * band1
        band1 += f * (noise - low1 - damping * band1)
        low2 += f * band2
        band2 += f * (band1 - low2 - damping * band2)

        soft1 += smooth * (band2 - soft1)
        soft2 += smooth * (soft1 - soft2)

        // Squared sines start and end with zero slope, so the breath eases in instead of arriving.
        val envelope = if (inhale) sin(PI * u.pow(1.5)).pow(2) else sin(PI * u.pow(0.6)).pow(2)
        out[i] = soft2 * envelope
        peak = maxOf(peak, abs(out[i]))
    }
    return ShortArray(n) { (out[it] / peak * 0.5 * Short.MAX_VALUE).toInt().toShort() }
}

/**
 * Makes a synthetic voice warmer: rolls off the bright top end and adds a little body in the low
 * mids, keeping the original loudness.
 */
fun warmVoice(samples: ShortArray, sampleRate: Int): ShortArray {
    if (samples.isEmpty()) return samples
    val top = 1 - exp(-2 * PI * 3000.0 / sampleRate)
    val body = 1 - exp(-2 * PI * 300.0 / sampleRate)
    var a = 0.0; var b = 0.0; var low = 0.0
    val out = DoubleArray(samples.size) {
        a += top * (samples[it] - a)
        b += top * (a - b)
        low += body * (b - low)
        b + 0.5 * low
    }
    val gain = samples.maxOf { abs(it.toInt()) } / out.maxOf { abs(it) }.coerceAtLeast(1.0)
    return ShortArray(samples.size) { (out[it] * gain).toInt().coerceIn(-32768, 32767).toShort() }
}

/**
 * Turns a voice into a whisper with a noise vocoder: the voice is split into frequency bands,
 * and each band's loudness over time shapes the same band of plain noise. The words stay, the
 * pitch goes. [voiced] mixes some of the original (warmed) voice back in: 0 is a pure whisper,
 * around 0.4 a soft, breathy voice.
 */
fun whisperVoice(samples: ShortArray, sampleRate: Int, voiced: Double): ShortArray {
    if (samples.isEmpty()) return samples
    val n = samples.size
    val random = Random(7)
    val noise = DoubleArray(n) { random.nextDouble() * 2 - 1 }
    val whisper = DoubleArray(n)
    val top = minOf(7000.0, sampleRate * 0.45)
    val bands = 16
    val follow = 1 - exp(-2 * PI * 40.0 / sampleRate)
    for (band in 0 until bands) {
        val centre = 250.0 * (top / 250.0).pow(band.toDouble() / (bands - 1))
        val voiceBand = bandPass(DoubleArray(n) { samples[it].toDouble() }, centre, sampleRate)
        val noiseBand = bandPass(noise, centre, sampleRate)
        val noiseLevel = sqrt(noiseBand.sumOf { it * it } / n).coerceAtLeast(1e-9)
        var envelope = 0.0
        for (i in 0 until n) {
            envelope += follow * (abs(voiceBand[i]) - envelope)
            whisper[i] += noiseBand[i] / noiseLevel * envelope
        }
    }
    val warm = warmVoice(samples, sampleRate)
    fun level(x: DoubleArray) = sqrt(x.sumOf { it * it } / n).coerceAtLeast(1e-9)
    val whisperGain = level(DoubleArray(n) { warm[it].toDouble() }) / level(whisper)
    val mixed = DoubleArray(n) { voiced * warm[it] + (1 - voiced) * whisper[it] * whisperGain }
    val gain = samples.maxOf { abs(it.toInt()) } / mixed.maxOf { abs(it) }.coerceAtLeast(1.0)
    return ShortArray(n) { (mixed[it] * gain).toInt().coerceIn(-32768, 32767).toShort() }
}

/** A two-pole band-pass filter around [centreHz]. */
private fun bandPass(x: DoubleArray, centreHz: Double, sampleRate: Int): DoubleArray {
    val w = 2 * PI * centreHz / sampleRate
    val alpha = sin(w) / (2 * 4.0)
    val b0 = alpha / (1 + alpha)
    val a1 = -2 * cos(w) / (1 + alpha)
    val a2 = (1 - alpha) / (1 + alpha)
    var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
    return DoubleArray(x.size) {
        val y = b0 * (x[it] - x2) - a1 * y1 - a2 * y2
        x2 = x1; x1 = x[it]; y2 = y1; y1 = y
        y
    }
}

fun styleVoice(samples: ShortArray, sampleRate: Int, style: VoiceStyle): ShortArray = when (style) {
    VoiceStyle.NATURAL -> warmVoice(samples, sampleRate)
    VoiceStyle.SOFT -> whisperVoice(samples, sampleRate, voiced = 0.4)
    VoiceStyle.WHISPER -> whisperVoice(samples, sampleRate, voiced = 0.0)
}

/** A short, soft tone used at phase changes when no voice is available. */
fun softTone(): ShortArray {
    val n = SAMPLE_RATE / 4
    return ShortArray(n) {
        val u = it.toDouble() / n
        (sin(2 * PI * 396.0 * it / SAMPLE_RATE) * sin(PI * u).pow(2) * 0.35 * Short.MAX_VALUE).toInt().toShort()
    }
}
