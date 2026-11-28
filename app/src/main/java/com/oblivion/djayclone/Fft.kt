package com.oblivion.djayclone

import java.util.concurrent.ConcurrentHashMap

/**
 * Small, dependency-free radix-2 Cooley-Tukey FFT - public-domain algorithm,
 * pure Kotlin, no NDK/JNI, no external library. Transforms `re`/`im` in
 * place; both must share a power-of-2 length.
 *
 * Shared utility rather than something private to one feature: the spectral
 * waveform, the key detector and anything later that works on decoded PCM
 * call this one implementation.
 *
 * The twiddle factors (cos/sin of -2*pi*k/n) are computed once per size and
 * cached. Computing them inside the butterfly loop meant about a million
 * double-precision cos/sin calls per 65,536-point transform, which dominated
 * key detection (60 such transforms per track); the table makes that cost
 * disappear and the values are bit-identical to the old per-call ones.
 */
object Fft {
    private class Twiddles(val cos: FloatArray, val sin: FloatArray)

    private val cache = ConcurrentHashMap<Int, Twiddles>()

    private fun twiddles(n: Int): Twiddles = cache.getOrPut(n) {
        val half = n / 2
        val c = FloatArray(half)
        val s = FloatArray(half)
        val step = -2.0 * Math.PI / n
        for (k in 0 until half) {
            c[k] = kotlin.math.cos(step * k).toFloat()
            s[k] = kotlin.math.sin(step * k).toFloat()
        }
        Twiddles(c, s)
    }

    fun transform(re: FloatArray, im: FloatArray) {
        val n = re.size
        require(n == im.size) { "re/im length mismatch: ${re.size} vs ${im.size}" }
        require(n and (n - 1) == 0) { "FFT size must be a power of 2, got $n" }
        if (n <= 1) return

        // Bit-reversal permutation - standard in-place iterative-FFT setup.
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                var tmp = re[i]; re[i] = re[j]; re[j] = tmp
                tmp = im[i]; im[i] = im[j]; im[j] = tmp
            }
        }

        val tw = twiddles(n)
        // Iterative Cooley-Tukey butterflies, doubling the sub-transform
        // length each pass until it covers the whole array.
        var len = 2
        while (len <= n) {
            val half = len / 2
            val stride = n / len
            var start = 0
            while (start < n) {
                for (k in 0 until half) {
                    val wr = tw.cos[k * stride]
                    val wi = tw.sin[k * stride]
                    val evenIdx = start + k
                    val oddIdx = start + k + half
                    val tr = re[oddIdx] * wr - im[oddIdx] * wi
                    val ti = re[oddIdx] * wi + im[oddIdx] * wr
                    re[oddIdx] = re[evenIdx] - tr
                    im[oddIdx] = im[evenIdx] - ti
                    re[evenIdx] += tr
                    im[evenIdx] += ti
                }
                start += len
            }
            len = len shl 1
        }
    }

    /** A Hann window of [size] points, computed once per size. */
    fun hann(size: Int): FloatArray = hannCache.getOrPut(size) {
        FloatArray(size) { i -> 0.5f * (1f - kotlin.math.cos(2.0 * Math.PI * i / (size - 1)).toFloat()) }
    }

    private val hannCache = ConcurrentHashMap<Int, FloatArray>()
}
