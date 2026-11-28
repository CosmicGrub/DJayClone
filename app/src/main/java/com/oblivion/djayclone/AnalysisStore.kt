package com.oblivion.djayclone

import android.content.Context
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer

/** What is kept per track so a second load does not decode or analyse anything. */
data class StoredAnalysis(val sourceDurationMs: Long, val result: AnalysisResult)

/**
 * Compact binary codec for [StoredAnalysis]: magic, version, then fixed fields and the float
 * arrays. Decode is strict: any size or bounds problem returns null and the track is simply
 * analysed again. Pure Kotlin, JVM-tested.
 */
object AnalysisCodec {
    private const val MAGIC = 0x444A4131 // "DJA1"
    private const val VERSION = 1
    private const val MAX_BUCKETS = 4096
    private const val MAX_KEY_BYTES = 16

    fun encode(s: StoredAnalysis): ByteArray {
        val r = s.result
        val n = r.waveform.size
        val keyBytes = (r.key ?: "").toByteArray(Charsets.UTF_8).let { if (it.size > MAX_KEY_BYTES) it.copyOf(MAX_KEY_BYTES) else it }
        val size = 4 + 4 + 8 + 8 + 4 + 3 + 4 + 4 + 4 + 1 + keyBytes.size + n * 4 * 4
        val b = ByteBuffer.allocate(size)
        b.putInt(MAGIC).putInt(VERSION).putLong(s.sourceDurationMs).putLong(r.analyzedMs).putInt(n)
        b.put(if (r.bpm != null) 1 else 0).put(if (r.key != null) 1 else 0).put(if (r.autoGain != null) 1 else 0)
        b.putFloat(r.bpm ?: 0f).putFloat(r.autoGain ?: 0f).putFloat(0f)
        b.put(keyBytes.size.toByte()).put(keyBytes)
        for (a in listOf(r.waveform, r.spectral.bass, r.spectral.mid, r.spectral.treble)) for (v in a) b.putFloat(v)
        return b.array()
    }

    fun decode(bytes: ByteArray?): StoredAnalysis? {
        if (bytes == null || bytes.size < 40) return null
        return try {
            val b = ByteBuffer.wrap(bytes)
            if (b.int != MAGIC || b.int != VERSION) return null
            val duration = b.long
            val analyzed = b.long
            val n = b.int
            if (n !in 1..MAX_BUCKETS || duration < 0 || analyzed < 0) return null
            val hasBpm = b.get().toInt() == 1
            val hasKey = b.get().toInt() == 1
            val hasGain = b.get().toInt() == 1
            val bpm = b.float
            val gain = b.float
            b.float // reserved
            val keyLen = b.get().toInt()
            if (keyLen !in 0..MAX_KEY_BYTES || b.remaining() != keyLen + n * 16) return null
            val keyBytes = ByteArray(keyLen).also { b.get(it) }
            fun floats() = FloatArray(n) { b.float }
            val wave = floats()
            val bass = floats()
            val mid = floats()
            val treble = floats()
            val ok = (wave + bass + mid + treble).all { !it.isNaN() && !it.isInfinite() }
            if (!ok || (hasBpm && !BpmMath.isValid(bpm)) || (hasGain && (gain.isNaN() || gain < 0f || gain > 1f))) return null
            StoredAnalysis(
                duration,
                AnalysisResult(
                    waveform = wave,
                    bpm = if (hasBpm) bpm else null,
                    spectral = SpectralWaveform(bass, mid, treble),
                    key = if (hasKey) String(keyBytes, Charsets.UTF_8) else null,
                    autoGain = if (hasGain) gain else null,
                    analyzedMs = analyzed,
                )
            )
        } catch (e: Exception) {
            null
        }
    }
}

/** Files under cacheDir/analysis, one per track: the OS may clear them, and then the track is just analysed again. */
class AnalysisStore private constructor(private val dir: File) {

    private fun file(uri: Uri): File = File(dir, TrackId.from(uri).cacheKey().filter { it.isLetterOrDigit() || it == '_' || it == '-' } + ".dja")

    /** The stored result if one exists for this track and its length still matches [durationMs] within 100 ms. */
    fun get(uri: Uri, durationMs: Long): AnalysisResult? {
        val f = file(uri)
        if (!f.exists()) return null
        val stored = AnalysisCodec.decode(runCatching { f.readBytes() }.getOrNull())
        if (stored == null) { runCatching { f.delete() }; return null }
        return if (kotlin.math.abs(stored.sourceDurationMs - durationMs) <= 100) stored.result else null
    }

    fun put(uri: Uri, durationMs: Long, result: AnalysisResult) {
        runCatching {
            dir.mkdirs()
            val f = file(uri)
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeBytes(AnalysisCodec.encode(StoredAnalysis(durationMs, result)))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    companion object {
        @Volatile private var instance: AnalysisStore? = null
        fun get(context: Context): AnalysisStore =
            instance ?: synchronized(this) {
                instance ?: AnalysisStore(File(context.applicationContext.cacheDir, "analysis")).also { instance = it }
            }
    }
}
