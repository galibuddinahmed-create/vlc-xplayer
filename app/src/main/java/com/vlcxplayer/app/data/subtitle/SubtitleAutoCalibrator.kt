package com.vlcxplayer.app.data.subtitle

import com.vlcxplayer.app.util.recoverableResult
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.sqrt

data class CalibrationResult(
    val offsetMs: Long,
    val fpsScale: Double,
    val confidencePercent: Int,
    val summary: String,
    val calibratedFile: File?
)

/**
 * 3-Layer On-Device Subtitle Auto-Calibration Engine:
 * 1. FPS Drift Correction: Detects PAL (25fps) vs Film (23.976fps) vs NTSC (29.97fps) mismatches
 *    and rescales cue timestamps to eliminate progressive drift.
 * 2. Audio Speech-Activity (VAD) Cross-Correlation: Decodes a lightweight 100ms RMS audio envelope
 *    directly from the video's audio track via MediaExtractor + MediaCodec and cross-correlates
 *    against parsed subtitle dialogue onsets across [-25s .. +25s] to lock in exact timing.
 * 3. Instant 1-Tap Hear-and-Sync: Aligns exact delay from any cue tapped while listening.
 */
object SubtitleAutoCalibrator {

    private const val BIN_MS = 100L // 100ms time grid
    private const val ANALYSIS_WINDOW_MS = 180_000L // 3-minute analysis segment
    private const val ONSET_MS = 600L
    private const val MAX_LAG_BINS = 250 // +/- 25.0 seconds

    suspend fun autoCalibrate(
        context: Context,
        videoUri: Uri,
        srtFile: File,
        videoFps: Double?,
        subtitleFpsHint: Double?,
        currentPositionMs: Long,
        durationMs: Long,
        playingAudioOrdinal: Int? = null,
        onProgress: (String) -> Unit = {}
    ): CalibrationResult = withContext(Dispatchers.Default) {
        val rawCues = SrtParser.parse(srtFile)
        val dialogue = rawCues.filter { it.text.isNotBlank() }
        if (dialogue.size < 5) {
            return@withContext CalibrationResult(
                0L, 1.0, 0, "Not enough readable dialogue cues to auto-calibrate.", null
            )
        }

        val requestedScale = if (videoFps != null && subtitleFpsHint != null &&
            needsScaling(videoFps, subtitleFpsHint)) {
            normalizedFps(subtitleFpsHint) / normalizedFps(videoFps)
        } else 1.0
        // Do not change source format or bake a partially readable SRT.
        val rewriteCues = if (requestedScale != 1.0 && SrtParser.canRewriteAsSrt(srtFile)) {
            recoverableResult { SrtParser.parseForRewrite(srtFile) }.getOrNull()
        } else null
        val fpsScale = if (rewriteCues != null) requestedScale else 1.0
        val fpsNote = if (fpsScale != 1.0) {
            String.format(Locale.ROOT, "FPS scaled (%.3f → %.3f)", subtitleFpsHint, videoFps)
        } else ""
        val skippedFps = if (requestedScale != 1.0 && rewriteCues == null)
            " FPS adjustment skipped to preserve the original subtitle format." else ""

        fun writeScaled(offsetMs: Long): File? {
            val cues = rewriteCues ?: return null
            val dest = recoverableResult { File.createTempFile("synced_", ".srt", srtFile.parentFile) }.getOrNull()
                ?: return null
            try {
                return SrtParser.writeCalibratedSrt(cues, offsetMs, fpsScale, dest)
            } catch (_: Exception) {
                // Do not switch to an empty file. A runtime offset alone would not be valid
                // when it was estimated on the scaled cue timeline.
                dest.delete()
                return null
            }
        }

        fun noAudio(reason: String): CalibrationResult {
            val out = writeScaled(0L)
            return if (out == null) CalibrationResult(
                0L, 1.0, 0, reason + skippedFps, null
            ) else CalibrationResult(
                0L, fpsScale, 0, "$fpsNote using the available rate hint. $reason", out
            )
        }

        val scaledDialogue = if (fpsScale != 1.0) dialogue.map {
            it.copy(startMs = (it.startMs * fpsScale).toLong(), endMs = (it.endMs * fpsScale).toLong())
        } else dialogue

        val isNetworkStream = videoUri.scheme.equals("http", true) ||
            videoUri.scheme.equals("https", true) || videoUri.scheme.equals("rtsp", true)
        if (isNetworkStream) return@withContext noAudio(
            "Live audio analysis is unavailable for streams. Use Hear & Sync."
        )

        val windowStartMs = chooseWindowStart(scaledDialogue, currentPositionMs, durationMs)
        val windowDurationMs = if (durationMs > 0L) minOf(ANALYSIS_WINDOW_MS, durationMs - windowStartMs) else ANALYSIS_WINDOW_MS
        if (windowDurationMs < 10_000L) return@withContext noAudio(
            "Not enough audio to estimate an offset. Use Hear & Sync."
        )

        onProgress("Analyzing speech starts on the playing audio track…")
        val audioActivity = extractAudioSpeechEnvelope(
            context, videoUri, windowStartMs, windowDurationMs,
            numBins = ((windowDurationMs + BIN_MS - 1) / BIN_MS).toInt(),
            playingAudioOrdinal = playingAudioOrdinal
        )
        if (audioActivity == null || audioActivity.all { it == 0f }) return@withContext noAudio(
            "Could not analyze the playing audio track. Use Hear & Sync."
        )

        onProgress("Matching subtitle and speech starts…")
        val subtitleActivity = buildSubtitleActivityVector(scaledDialogue, windowStartMs, audioActivity.size)
        val (bestLagBins, confidence) = findBestLag(speechOnsets(audioActivity), subtitleActivity)
        if (confidence == 0) return@withContext noAudio("Inconclusive audio match; no audio offset applied.")

        val offset = bestLagBins * BIN_MS
        val file = writeScaled(offset)
        if (rewriteCues != null && file == null) return@withContext CalibrationResult(
            0L, 1.0, 0, "Adjusted subtitle could not be saved. Current timing kept.", null
        )
        val seconds = String.format(Locale.ROOT, "%+.1fs", offset / 1000.0)
        val summary = buildString {
            append("Auto-calibrated: $seconds ($confidence% match)")
            if (fpsNote.isNotBlank()) append(" • $fpsNote")
            append(skippedFps)
        }
        CalibrationResult(offset, fpsScale, confidence, summary, file)
    }

    // Prefer the scene around playback when it has enough dialogue. Otherwise favor the
    // first reasonably dense minute rather than anchoring on an isolated opening credit.
    internal fun chooseWindowStart(cues: List<SubtitleCue>, positionMs: Long, durationMs: Long): Long {
        val candidate = (positionMs - 20_000L).coerceAtLeast(0L)
        val preferred = if (cues.count { it.startMs >= candidate && it.startMs - candidate < 60_000L } >= 5) {
            candidate
        } else {
            val starts = cues.map { it.startMs }.sorted()
            val dense = (0..starts.size - 5).firstOrNull { i -> starts[i + 4] - starts[i] < 60_000L }
            ((dense?.let { starts[it] } ?: starts.firstOrNull() ?: 0L) - 15_000L).coerceAtLeast(0L)
        }
        return if (durationMs > 0L) preferred.coerceAtMost((durationMs - 60_000L).coerceAtLeast(0L))
            else preferred
    }

    /**
     * Layer 3: Instant 1-tap calibration when the user taps a dialogue cue right as they hear it.
     */
    fun computeManualSyncOffset(currentVideoPositionMs: Long, spokenCue: SubtitleCue): Long {
        return currentVideoPositionMs - spokenCue.startMs
    }

    internal fun buildSubtitleActivityVector(
        cues: List<SubtitleCue>, windowStartMs: Long, numBins: Int
    ): FloatArray {
        val vector = FloatArray(numBins)
        if (numBins == 0) return vector
        val windowEndMs = windowStartMs + numBins * BIN_MS
        for (cue in cues) {
            if (cue.startMs !in windowStartMs until windowEndMs) continue
            val start = ((cue.startMs - windowStartMs) / BIN_MS).toInt()
            val end = minOf(cue.endMs, cue.startMs + ONSET_MS, windowEndMs)
            for (bin in start..((end - 1 - windowStartMs) / BIN_MS).toInt()) {
                // Highest weight at subtitle onset: extended on-screen time is not speech.
                val weight = 1f - (bin - start).toFloat() / (ONSET_MS / BIN_MS + 1)
                vector[bin] = maxOf(vector[bin], weight)
            }
        }
        return vector
    }

    internal fun speechOnsets(envelope: FloatArray): FloatArray = FloatArray(envelope.size) { i ->
        // Suppress steady speech/background sounds while keeping first audible energy.
        val preceding = (maxOf(0, i - 2) until i).maxOfOrNull { envelope[it] } ?: 0f
        (envelope[i] - preceding).coerceAtLeast(0f)
    }

    // Use each rate's nearest standard representation for real conversions, but don't
    // manufacture drift from a rounded hint when the two rates share a family. Families
    // keep integer multiples together (24/48, 30/60, 25/50).
    private val rateFamilies = listOf(
        setOf(24.0, 48.0),
        setOf(30.0, 60.0),
        setOf(25.0, 50.0)
    )
    private val normalizedRates = rateFamilies.flatten()
    private const val FPS_TOLERANCE = 0.003
    private fun normalizedFps(fps: Double): Double {
        for (whole in normalizedRates) {
            val fractional = whole * 1000 / 1001
            if (abs(fps - whole) <= FPS_TOLERANCE) return whole
            if (abs(fps - fractional) <= FPS_TOLERANCE) return fractional
        }
        return fps
    }

    private fun rateMatches(value: Double, whole: Double): Boolean =
        value == whole || value == whole * 1000 / 1001

    internal fun needsScaling(video: Double, subtitle: Double): Boolean {
        if (video !in 15.0..65.0 || subtitle !in 15.0..65.0) return false
        val v = normalizedFps(video)
        val s = normalizedFps(subtitle)
        val sameFamily = rateFamilies.any { family ->
            family.any { rateMatches(v, it) } && family.any { rateMatches(s, it) }
        }
        if (sameFamily) return false
        return abs(s / v - 1.0) > 0.0005
    }

    /**
     * Normalized cross-correlation across lags. Positive means subtitles should move later.
     */
    internal fun findBestLag(audio: FloatArray, sub: FloatArray): Pair<Int, Int> {
        val n = minOf(audio.size, sub.size)
        if (n < 100) return 0 to 0
        val radius = minOf(MAX_LAG_BINS, if (n < 300) n / 10 else n / 4)
        val samePeakRadius = minOf(10, maxOf(3, radius / 2))
        val scores = DoubleArray(2 * radius + 1)
        var best = 0
        var peak = 0.0
        for (lag in -radius..radius) {
            var x = 0.0
            var y = 0.0
            var xx = 0.0
            var yy = 0.0
            var xy = 0.0
            val count = n - abs(lag)
            for (i in maxOf(0, lag) until minOf(n, n + lag)) {
                val a = audio[i].toDouble()
                val b = sub[i - lag].toDouble()
                x += a
                y += b
                xx += a * a
                yy += b * b
                xy += a * b
            }
            val varianceA = xx - x * x / count
            val varianceB = yy - y * y / count
            if (varianceA < 1e-8 || varianceB < 1e-8) continue
            val score = (xy - x * y / count) / sqrt(varianceA * varianceB)
            scores[lag + radius] = score
            if (score > peak || (score == peak && abs(lag) < abs(best))) {
                peak = score
                best = lag
            }
        }
        // Neighbouring bins belong to the same peak. Reject flat or repeated matches.
        val second = scores.indices.filter { abs(it - radius - best) > samePeakRadius }.maxOfOrNull { scores[it] } ?: return 0 to 0
        if (peak < 0.30 || peak - second < 0.05) return 0 to 0
        return best to (100 * peak).toInt().coerceIn(1, 100)
    }

    /**
     * Extracts a lightweight 100ms speech-activity envelope directly from the video's audio track
     * using Android's MediaExtractor + MediaCodec.
     */
    private suspend fun extractAudioSpeechEnvelope(
        context: Context,
        uri: Uri,
        startMs: Long,
        durationMs: Long,
        numBins: Int,
        playingAudioOrdinal: Int?
    ): FloatArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(context, uri, null)
            val audioTracks = (0 until extractor.trackCount).mapNotNull { index ->
                val format = extractor.getTrackFormat(index)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) index to format else null
            }
            val selected = if (playingAudioOrdinal != null) audioTracks.getOrNull(playingAudioOrdinal)
                else audioTracks.singleOrNull()
            val (audioTrackIndex, audioFormat) = selected ?: return null

            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return null
            extractor.selectTrack(audioTrackIndex)
            extractor.seekTo(startMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(audioFormat, null, null, 0)
            codec.start()

            val binEnergy = DoubleArray(numBins)
            val binCounts = IntArray(numBins)
            val endUs = (startMs + durationMs) * 1000L
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var iterations = 0

            while (!outputDone && iterations < 40_000) {
                if (iterations % 64 == 0) coroutineContext.ensureActive()
                iterations++
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        val inputBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inputBuf, 0)
                        val sampleTime = extractor.sampleTime
                        if (sampleSize < 0 || sampleTime > endUs) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 5_000)
                if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        val relMs = (info.presentationTimeUs / 1000L) - startMs
                        val bin = (relMs / BIN_MS).toInt()
                        if (relMs >= 0 && bin in 0 until numBins) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            // Read every channel. A fixed stride can miss a center dialogue channel.
                            var sumSq = 0.0
                            var samples = 0
                            while (outBuf.remaining() >= 2) {
                                val lo = outBuf.get().toInt() and 0xFF
                                val hi = outBuf.get().toInt()
                                val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
                                sumSq += sample * sample
                                samples++
                            }
                            if (samples > 0) {
                                binEnergy[bin] += sqrt(sumSq / samples)
                                binCounts[bin]++
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }

            // Convert raw RMS into adaptive speech-activity score (suppressing constant ambient noise)
            val lastBin = binCounts.indexOfLast { it > 0 }
            if (lastBin < 99) return null
            val rms = FloatArray(lastBin + 1) { i ->
                if (binCounts[i] > 0) (binEnergy[i] / binCounts[i]).toFloat() else 0f
            }
            val sortedMeasured = rms.indices.filter { binCounts[it] > 0 }.map { rms[it] }.sorted()
            if (sortedMeasured.isEmpty() || sortedMeasured.last() <= 0.001f) return null
            val sortedAudible = sortedMeasured.filter { it > 0.001f }
            val noiseFloor = sortedMeasured[(sortedMeasured.size * 0.25).toInt()]
            val speechPeak = sortedAudible[(sortedAudible.size * 0.85).toInt()].coerceAtLeast(noiseFloor + 0.01f)
            val threshold = noiseFloor + (speechPeak - noiseFloor) * 0.28f

            FloatArray(rms.size) { i ->
                if (rms[i] > threshold) {
                    ((rms[i] - threshold) / (speechPeak - threshold)).coerceIn(0.2f, 1.0f)
                } else {
                    0f
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            recoverableResult { codec?.stop() }
            recoverableResult { codec?.release() }
            recoverableResult { extractor.release() }
        }
    }
}
