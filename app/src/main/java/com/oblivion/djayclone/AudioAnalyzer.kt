package com.oblivion.djayclone

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class AnalysisResult(
    val waveform: FloatArray,   // fixed-size amplitude buckets, 0..1, for drawing
    val bpm: Float?,            // null if detection failed
    val spectral: SpectralWaveform,   // per-bucket bass/mid/treble split, for spectral-colored drawing
    val key: String?,           // Camelot notation ("8B" etc) from KeyDetector, null if detection failed
    // Suggested GAIN slider value (0f..1f) to bring this track's overall
    // level toward AUTO_GAIN_CEILING_DBFS, or null if the track was too
    // near-silent to measure meaningfully. Attenuation-only by construction
    // (see AudioAnalyzer.estimateAutoGain's own doc) - never > 1f, since
    // DeckViewModel.setEffectiveVolume() coerces player.volume to Android's
    // hard 0f..1f ceiling anyway, so a value >1f could never actually boost
    // anything even if this returned one.
    val autoGain: Float?,
    /** How much of the track (from 0) the waveform/spectral buckets cover. */
    val analyzedMs: Long = 0L,
)

/** Tempo, key and Auto Gain, measured on the first three minutes and available before the whole-track waveform is done. */
data class AnalysisHead(val bpm: Float?, val key: String?, val autoGain: Float?)

/**
 * Per-bucket relative frequency-band energy, aligned 1:1 with
 * [AnalysisResult.waveform]'s buckets (same [WAVEFORM_BUCKETS] length). Each
 * bucket's three values are normalized to sum to ~1 - a relative-dominance
 * split ready to weight-blend three anchor colors directly, not an absolute
 * loudness measure.
 */
data class SpectralWaveform(
    val bass: FloatArray,
    val mid: FloatArray,
    val treble: FloatArray,
)

/**
 * Decodes an arbitrary audio file (whatever container/codec MediaExtractor +
 * the platform's MediaCodec support - which covers the same broad codec set
 * Media3 plays back) into mono PCM, then derives:
 *  - a downsampled waveform for drawing
 *  - a BPM estimate via onset-energy autocorrelation
 *
 * This is intentionally dependency-free (no FFmpeg/aubio) so it works with
 * whatever the OS decoder already handles; the FFmpeg extension mentioned in
 * Stage 1 only widens *playback* codec coverage, this analyzer rides on top
 * of the same platform decoders Media3 uses.
 */
object AudioAnalyzer {

    private const val ANALYSIS_TIMEOUT_US = 10_000L

    /** Seconds of audio from the start that BPM, key and gain are measured on. */
    private const val HEAD_SECONDS = 180

    /** The waveform covers the whole track up to this much; a longer mix is drawn up to here. */
    private const val MAX_WAVEFORM_SECONDS = 45 * 60

    /** One analysis at a time: each holds up to ~35 MB of PCM, and two decks loading together used to double that. */
    private val oneAtATime = Semaphore(1)

    /**
     * Analyses [uri]. A stored result (see [AnalysisStore]) is returned immediately with no decode.
     * Otherwise the file is decoded once: the waveform and its spectral colouring are built over
     * the WHOLE track as the audio streams past, while tempo, key and gain are measured on the
     * first [HEAD_SECONDS] and handed to [onHead] as soon as they are known (for a long track that
     * is well before the waveform finishes).
     */
    suspend fun analyze(context: Context, uri: Uri, onHead: (AnalysisHead) -> Unit = {}): AnalysisResult? =
        withContext(Dispatchers.Default) {
            try {
                oneAtATime.withPermit {
                    val durationMs = probeDurationMs(context, uri)
                    val store = AnalysisStore.get(context)
                    if (durationMs > 0) {
                        store.get(uri, durationMs)?.let { cached ->
                            onHead(AnalysisHead(cached.bpm, cached.key, cached.autoGain))
                            return@withPermit cached
                        }
                    }
                    decodeAndAnalyze(context, uri, { isActive }, onHead)?.also {
                        if (durationMs > 0) store.put(uri, durationMs, it)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // a superseded analysis must actually stop
            } catch (t: Throwable) {
                null
            }
        }

    private fun probeDurationMs(context: Context, uri: Uri): Long {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/") && f.containsKey(MediaFormat.KEY_DURATION)) {
                    return f.getLong(MediaFormat.KEY_DURATION) / 1000
                }
            }
            0L
        } catch (e: Exception) {
            0L
        } finally {
            try { extractor.release() } catch (_: Exception) { }
        }
    }

    /**
     * One streaming pass: decode to mono, feed every sample to the whole-track [WaveformBuilder],
     * keep only the first [HEAD_SECONDS] in memory for the tempo/key/gain measurements. The codec
     * and extractor are always released, cancellation is honoured, and a decoder that stops making
     * progress ends the pass instead of spinning.
     */
    private fun decodeAndAnalyze(context: Context, uri: Uri, alive: () -> Boolean, onHead: (AnalysisHead) -> Unit): AnalysisResult? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)

            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex == -1 || format == null) return null
            extractor.selectTrack(trackIndex)

            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(format, null, null, 0)
            c.start()

            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1
            if (channelCount < 1) channelCount = 1

            // How many frames to decode in all: the announced length, bounded; if the container
            // does not announce one, fall back to the head span only (as before).
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            val announced = if (durationUs > 0) durationUs * sampleRate / 1_000_000L else 0L
            val totalFrames = if (announced > 0) minOf(announced, sampleRate.toLong() * MAX_WAVEFORM_SECONDS) else sampleRate.toLong() * HEAD_SECONDS
            val headCap = minOf(totalFrames, sampleRate.toLong() * HEAD_SECONDS).toInt()

            val builder = WaveformBuilder(totalFrames, sampleRate)
            val head = FloatArray(headCap)
            var headSize = 0
            var headMeasured: AnalysisHead? = null
            var frames = 0L

            fun measureHead(): AnalysisHead {
                val pcm = if (headSize == head.size) head else head.copyOf(headSize)
                val h = AnalysisHead(estimateBpm(pcm, sampleRate), KeyDetector.detectKey(pcm, sampleRate), estimateAutoGain(pcm))
                headMeasured = h
                onHead(h)
                return h
            }

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idleLoops = 0

            while (!outputDone) {
                if (!alive()) return null
                var progressed = false
                if (!inputDone) {
                    val inIndex = c.dequeueInputBuffer(ANALYSIS_TIMEOUT_US)
                    if (inIndex >= 0) {
                        val inputBuffer = c.getInputBuffer(inIndex)!!
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            c.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(inIndex, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                        progressed = true
                    }
                }

                val outIndex = c.dequeueOutputBuffer(bufferInfo, ANALYSIS_TIMEOUT_US)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // The real output layout can differ from the container's claim.
                    val out = c.outputFormat
                    if (out.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channelCount = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    if (out.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    progressed = true
                } else if (outIndex >= 0) {
                    progressed = true
                    if (bufferInfo.size > 0) {
                        val outputBuffer = c.getOutputBuffer(outIndex)!!
                        outputBuffer.position(bufferInfo.offset)
                        outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                        val shortBuf = outputBuffer.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val frameCount = shortBuf.remaining() / channelCount
                        for (f in 0 until frameCount) {
                            if (frames >= totalFrames) { outputDone = true; break }
                            var sum = 0
                            for (ch in 0 until channelCount) sum += shortBuf.get(f * channelCount + ch)
                            val mono = (sum / channelCount) / 32768f
                            if (headSize < head.size) head[headSize++] = mono
                            builder.add(mono)
                            frames++
                            if (headMeasured == null && headSize == head.size) measureHead()
                        }
                    }
                    c.releaseOutputBuffer(outIndex, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                }

                // ~10 s of no input accepted and no output produced: the decoder is wedged.
                idleLoops = if (progressed) 0 else idleLoops + 1
                if (idleLoops > 500) return null
            }

            if (frames == 0L) return null
            val h = headMeasured ?: measureHead()
            val (waveform, spectral) = builder.result()
            return AnalysisResult(waveform, h.bpm, spectral, h.key, h.autoGain, analyzedMs = frames * 1000L / sampleRate)
        } finally {
            try { codec?.stop() } catch (_: Exception) { }
            try { codec?.release() } catch (_: Exception) { }
            try { extractor.release() } catch (_: Exception) { }
        }
    }

    /**
     * Energy-onset autocorrelation BPM estimate: compute short-time energy,
     * take the positive-diff onset envelope, autocorrelate it over a lag
     * range wide enough to span the full genre spectrum - slow ballads and
     * downtempo/ambient (~55 BPM) through hardcore/drum & bass (~190 BPM) -
     * then refine the winning lag with parabolic interpolation across its
     * neighbors so the result isn't quantized to whole-BPM steps.
     */
    private fun estimateBpm(pcm: FloatArray, sampleRate: Int): Float? {
        val hop = 512
        val windowSize = 1024
        if (pcm.size < windowSize * 4) return null

        val frameCount = (pcm.size - windowSize) / hop
        if (frameCount < 8) return null

        val energy = FloatArray(frameCount)
        for (i in 0 until frameCount) {
            val start = i * hop
            var sum = 0f
            for (j in 0 until windowSize) {
                val s = pcm[start + j]
                sum += s * s
            }
            energy[i] = sum / windowSize
        }

        // Positive-difference onset envelope.
        val onset = FloatArray(frameCount)
        for (i in 1 until frameCount) {
            onset[i] = max(0f, energy[i] - energy[i - 1])
        }

        val framesPerSecond = sampleRate.toFloat() / hop
        // Wide net across genres: downtempo/ambient/ballad up through
        // hardcore/D&B. Octave-folding below picks the musically sane match.
        val minBpm = 55f
        val maxBpm = 200f
        val minLag = (framesPerSecond * 60f / maxBpm).toInt().coerceAtLeast(1)
        val maxLag = (framesPerSecond * 60f / minBpm).toInt().coerceAtMost(frameCount - 2)
        if (minLag >= maxLag) return null

        fun scoreAt(lag: Int): Float {
            var score = 0f
            var n = 0
            for (i in lag until frameCount) {
                score += onset[i] * onset[i - lag]
                n++
            }
            return if (n > 0) score / n else 0f
        }

        var bestLag = -1
        var bestScore = -1f
        for (lag in minLag..maxLag) {
            val score = scoreAt(lag)
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }
        if (bestLag <= 0) return null

        // Parabolic interpolation around the best lag for sub-integer BPM
        // precision ("ultrafine" tuning) instead of snapping to whole lags.
        val refinedLag = if (bestLag > minLag && bestLag < maxLag) {
            val sMinus = scoreAt(bestLag - 1)
            val sCenter = bestScore
            val sPlus = scoreAt(bestLag + 1)
            val denom = sMinus - 2f * sCenter + sPlus
            if (abs(denom) > 1e-9f) {
                val offset = 0.5f * (sMinus - sPlus) / denom
                bestLag + offset.coerceIn(-1f, 1f)
            } else bestLag.toFloat()
        } else bestLag.toFloat()

        val bpm = 60f * framesPerSecond / refinedLag
        // Fold into a sane DJ range (some tracks autocorrelate at half/double
        // tempo - e.g. a 174 BPM D&B track can autocorrelate at 87).
        var folded = bpm
        while (folded < 70f) folded *= 2f
        while (folded > 190f) folded /= 2f
        return folded
    }

    // An engineering reference, not a broadcast-loudness-standard constant
    // (no true LUFS/K-weighting here, same "plain, disclosed approximation"
    // spirit as estimateBpm's octave-folding above) - roughly where a
    // hot-mastered modern track's overall RMS sits. Tracks measuring at or
    // above this get pulled down toward it; quieter tracks are left alone
    // (see the doc on AnalysisResult.autoGain for why boosting isn't done -
    // or even possible downstream).
    private const val AUTO_GAIN_CEILING_DBFS = -12.0
    private const val AUTO_GAIN_MIN = 0.15f

    /**
     * Suggested GAIN slider value (0f..1f) that would bring this track's
     * overall RMS level down to AUTO_GAIN_CEILING_DBFS, or null if the
     * decoded audio is too near-silent to measure meaningfully (RMS ~0
     * would otherwise send log10 to -infinity).
     *
     * Whole-track plain RMS, not a perceptual/gated loudness measure - the
     * same pragmatic-approximation tier as this file's other measurements,
     * not a mastering-grade LUFS implementation. Deliberately attenuation-
     * only: if a track's RMS is already below the ceiling, the "ideal"
     * multiplier this formula would want is > 1f, which gets clamped to 1f
     * (leave it alone) rather than boosted - boosting a quiet track in
     * software risks clipping transients that were never actually near
     * 0dBFS, and DeckViewModel.setEffectiveVolume() coerces player.volume
     * to Android's hard 0f..1f range anyway, so anything above 1f could
     * never take effect downstream regardless.
     */
    private fun estimateAutoGain(pcm: FloatArray): Float? {
        if (pcm.isEmpty()) return null
        var sumSquares = 0.0
        for (sample in pcm) sumSquares += sample.toDouble() * sample.toDouble()
        val rms = kotlin.math.sqrt(sumSquares / pcm.size)
        if (rms < 1e-6) return null // near-silent - nothing meaningful to normalize against
        val trackDbfs = 20.0 * kotlin.math.log10(rms)
        val gain = Math.pow(10.0, (AUTO_GAIN_CEILING_DBFS - trackDbfs) / 20.0)
        return gain.toFloat().coerceIn(AUTO_GAIN_MIN, 1f)
    }
}
