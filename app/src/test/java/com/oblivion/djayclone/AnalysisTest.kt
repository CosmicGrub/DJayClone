package com.oblivion.djayclone

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisTest {

    private fun feed(b: WaveformBuilder, frames: Int, gen: (Int) -> Float) { for (i in 0 until frames) b.add(gen(i)) }

    @Test fun bassToneColoursEveryBucketBass() {
        val rate = 8000; val frames = rate * 10
        val b = WaveformBuilder(frames.toLong(), rate)
        feed(b, frames) { 0.5f * sin(2 * PI * 100 * it / rate).toFloat() }
        val (wave, spec) = b.result()
        assertEquals(300, wave.size)
        for (i in 0 until 300) {
            assertTrue("bucket $i bass=${spec.bass[i]}", spec.bass[i] > 0.8f)
            assertEquals(0.5f, wave[i], 0.05f)
        }
    }

    @Test fun midAndTrebleTonesLandInTheirBands() {
        val rate = 16000; val frames = rate * 6
        val mid = WaveformBuilder(frames.toLong(), rate).also { feed(it, frames) { i -> 0.4f * sin(2 * PI * 1000 * i / rate).toFloat() } }.result().second
        val tre = WaveformBuilder(frames.toLong(), rate).also { feed(it, frames) { i -> 0.4f * sin(2 * PI * 6000 * i / rate).toFloat() } }.result().second
        assertTrue("mid tone: bass=${mid.bass[150]} mid=${mid.mid[150]} treble=${mid.treble[150]}", mid.mid[150] > 0.8f)
        assertTrue("treble tone: bass=${tre.bass[150]} mid=${tre.mid[150]} treble=${tre.treble[150]}", tre.treble[150] > 0.8f)
    }

    @Test fun anImpulseLandsInTheBucketForItsPositionAcrossTheWholeTrack() {
        val rate = 8000; val frames = rate * 100 // a long track, 100 s
        val b = WaveformBuilder(frames.toLong(), rate)
        val at = frames * 7 / 10
        feed(b, frames) { if (it == at) 1f else 0f }
        val (wave, _) = b.result()
        val hit = wave.indices.maxByOrNull { wave[it] }!!
        assertEquals(210, hit) // 70% of 300 buckets
        assertEquals(1f, wave[hit], 0f)
        assertEquals(0f, wave[100], 0f)
    }

    @Test fun silenceAndShortStreamsAreNeutralNotBroken() {
        val rate = 8000
        val silent = WaveformBuilder(80_000, rate).also { feed(it, 80_000) { 0f } }.result()
        assertTrue(silent.second.mid.all { it == 1f })
        val tiny = WaveformBuilder(500, rate).also { feed(it, 500) { i -> sin(i * 0.3).toFloat() } }.result()
        assertEquals(300, tiny.first.size)
        assertTrue(tiny.second.bass.none { it.isNaN() })
        // a stream shorter than announced leaves later buckets empty and neutral
        val cut = WaveformBuilder(80_000, rate).also { feed(it, 20_000) { 0.3f } }.result()
        assertEquals(0f, cut.first[299], 0f)
        assertEquals(1f, cut.second.mid[299], 0f)
        // a stream longer than announced folds into the last bucket instead of overflowing
        val long = WaveformBuilder(1_000, rate).also { feed(it, 5_000) { 0.2f } }.result()
        assertEquals(0.2f, long.first[299], 1e-6f)
    }

    private fun sample() = AnalysisResult(
        waveform = FloatArray(300) { it / 300f },
        bpm = 123.8f,
        spectral = SpectralWaveform(FloatArray(300) { 0.2f }, FloatArray(300) { 0.5f }, FloatArray(300) { 0.3f }),
        key = "11A",
        autoGain = 0.42f,
        analyzedMs = 361_000,
    )

    @Test fun storedAnalysisRoundTrips() {
        val s = StoredAnalysis(361_042, sample())
        val back = AnalysisCodec.decode(AnalysisCodec.encode(s))!!
        assertEquals(361_042L, back.sourceDurationMs)
        assertEquals(361_000L, back.result.analyzedMs)
        assertEquals(123.8f, back.result.bpm!!, 0f)
        assertEquals("11A", back.result.key)
        assertEquals(0.42f, back.result.autoGain!!, 0f)
        assertArrayEquals(s.result.waveform, back.result.waveform, 0f)
        assertArrayEquals(s.result.spectral.mid, back.result.spectral.mid, 0f)
    }

    @Test fun missingFieldsStayMissing() {
        val r = sample().copy(bpm = null, key = null, autoGain = null)
        val back = AnalysisCodec.decode(AnalysisCodec.encode(StoredAnalysis(1000, r)))!!
        assertNull(back.result.bpm); assertNull(back.result.key); assertNull(back.result.autoGain)
    }

    @Test fun corruptStoresAreRejectedNotTrusted() {
        val good = AnalysisCodec.encode(StoredAnalysis(1000, sample()))
        assertNotNull(AnalysisCodec.decode(good))
        assertNull(AnalysisCodec.decode(null))
        assertNull(AnalysisCodec.decode(ByteArray(10)))
        assertNull(AnalysisCodec.decode(good.copyOf(good.size - 1)))           // truncated
        assertNull(AnalysisCodec.decode(good + byteArrayOf(0)))                 // trailing junk
        assertNull(AnalysisCodec.decode(good.copyOf().also { it[0] = 0 }))      // wrong magic
        assertNull(AnalysisCodec.decode(good.copyOf().also { it[7] = 9 }))      // wrong version
        val nan = good.copyOf()
        for (i in nan.size - 4 until nan.size) nan[i] = 0xFF.toByte()           // last float = NaN
        assertNull(AnalysisCodec.decode(nan))
    }

    @Test fun theFasterFftStillFindsTheRightBin() {
        val n = 4096; val k = 100
        val re = FloatArray(n) { sin(2 * PI * k * it / n).toFloat() }
        val im = FloatArray(n)
        Fft.transform(re, im)
        val mags = FloatArray(n / 2) { kotlin.math.sqrt(re[it] * re[it] + im[it] * im[it]) }
        assertEquals(k, mags.indices.maxByOrNull { mags[it] }!!)
        assertEquals(n / 2f, mags[k], n * 0.001f)
        // repeated and concurrent-size use hits the cache without changing results
        val re2 = FloatArray(n) { sin(2 * PI * k * it / n).toFloat() }
        val im2 = FloatArray(n)
        Fft.transform(re2, im2)
        assertArrayEquals(re, re2, 0f)
        assertEquals(0f, Fft.hann(8)[0], 0f)
        assertEquals(0f, Fft.hann(8)[7], 1e-6f)
    }
}
