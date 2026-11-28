package com.oblivion.djayclone

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Builds the overview waveform (peak per bucket) and its spectral colouring (bass / mid / treble
 * share per bucket) from mono samples fed one at a time, in order, over the WHOLE track. Nothing
 * is buffered but one 1024-sample FFT window, so a 40-minute mix costs the same memory as a short
 * track. Pure Kotlin (no Android), JVM-tested.
 *
 * Buckets divide the track evenly by [totalFrames]; if the decoder delivers a different number of
 * frames than announced, extra frames fold into the last bucket and a short stream leaves later
 * buckets empty (neutral colour, zero height). The spectral window for a bucket is centred in it,
 * same as the per-bucket FFT the old whole-buffer version used.
 */
class WaveformBuilder(
    private val totalFrames: Long,
    private val sampleRate: Int,
    private val buckets: Int = BUCKETS,
) {
    companion object {
        const val BUCKETS = 300
        const val FFT_SIZE = 1024
        private const val BASS_MAX_HZ = 250f
        private const val TREBLE_MIN_HZ = 4000f
    }

    private val peaks = FloatArray(buckets)
    private val bass = FloatArray(buckets)
    private val mid = FloatArray(buckets)
    private val treble = FloatArray(buckets)
    private val filled = BooleanArray(buckets)
    private val re = FloatArray(FFT_SIZE)
    private val im = FloatArray(FFT_SIZE)
    private val hann = Fft.hann(FFT_SIZE)

    private var frame = 0L
    private var captureBucket = 0   // next bucket still waiting for its spectral window
    private var captureFill = -1    // -1 = not capturing, else samples captured so far

    private fun bucketOf(f: Long): Int =
        if (totalFrames <= 0) 0 else min(buckets - 1, (f * buckets / totalFrames).toInt())

    private fun windowStart(b: Int): Long =
        max(0L, ((b + 0.5) * totalFrames / buckets).toLong() - FFT_SIZE / 2)

    fun add(sample: Float) {
        val b = bucketOf(frame)
        val a = abs(sample)
        if (a > peaks[b]) peaks[b] = a
        if (captureFill >= 0) {
            re[captureFill] = sample * hann[captureFill]
            im[captureFill] = 0f
            captureFill++
            if (captureFill == FFT_SIZE) finishCapture()
        } else if (captureBucket < buckets && frame >= windowStart(captureBucket)) {
            re[0] = sample * hann[0]
            im[0] = 0f
            captureFill = 1
        }
        frame++
    }

    private fun finishCapture() {
        Fft.transform(re, im)
        var bassE = 0f
        var midE = 0f
        var trebleE = 0f
        for (k in 1 until FFT_SIZE / 2) {
            val hz = k.toFloat() * sampleRate / FFT_SIZE
            val mag = sqrt(re[k] * re[k] + im[k] * im[k])
            when {
                hz < BASS_MAX_HZ -> bassE += mag
                hz < TREBLE_MIN_HZ -> midE += mag
                else -> trebleE += mag
            }
        }
        val b = captureBucket
        val total = bassE + midE + trebleE
        if (total > 1e-6f) {
            bass[b] = bassE / total; mid[b] = midE / total; treble[b] = trebleE / total
        } else {
            mid[b] = 1f // near-silence: neutral rather than black
        }
        filled[b] = true
        captureBucket++
        captureFill = -1
        // On a very short track one 1024-sample window spans several buckets: the buckets whose
        // window would already have started share this result instead of being left empty.
        while (captureBucket < buckets && windowStart(captureBucket) <= frame) {
            bass[captureBucket] = bass[b]; mid[captureBucket] = mid[b]; treble[captureBucket] = treble[b]
            filled[captureBucket] = true
            captureBucket++
        }
    }

    /** The finished arrays. Safe to call once the stream has ended. */
    fun result(): Pair<FloatArray, SpectralWaveform> {
        if (captureFill > 0) { // stream ended inside a window: zero-pad it
            for (i in captureFill until FFT_SIZE) { re[i] = 0f; im[i] = 0f }
            finishCapture()
        }
        for (b in 0 until buckets) if (!filled[b]) mid[b] = 1f // no data: neutral mid
        return peaks.copyOf().also { p -> for (i in p.indices) p[i] = p[i].coerceIn(0f, 1f) } to
            SpectralWaveform(bass.copyOf(), mid.copyOf(), treble.copyOf())
    }
}
