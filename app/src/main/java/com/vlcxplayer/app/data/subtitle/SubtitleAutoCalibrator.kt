package com.vlcxplayer.app.data.subtitle

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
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
 *    against the parsed SRT dialogue intervals across [-25s .. +25s] to lock in exact timing.
 * 3. Instant 1-Tap Hear-and-Sync: Aligns exact delay from any cue tapped while listening.
 */
object SubtitleAutoCalibrator {

    private const val BIN_MS = 100L // 100ms time grid
    private const val ANALYSIS_WINDOW_MS = 180_000L // 3-minute analysis segment
    private const val MAX_LAG_BINS = 250 // +/- 25.0 seconds

    suspend fun autoCalibrate(
        context: Context,
        videoUri: Uri,
        srtFile: File,
        videoFps: Double?,
        subtitleFpsHint: Double?,
        currentPositionMs: Long,
        durationMs: Long,
        onProgress: (String) -> Unit = {}
    ): CalibrationResult = withContext(Dispatchers.Default) {
        val rawCues = SrtParser.parse(srtFile)
        if (rawCues.size < 5) {
            return@withContext CalibrationResult(
                offsetMs = 0L,
                fpsScale = 1.0,
                confidencePercent = 0,
                summary = "Not enough subtitle cues to auto-calibrate.",
                calibratedFile = null
            )
        }

        // Layer 1: FPS drift detection
        var fpsScale = 1.0
        var fpsNote = ""
        if (videoFps != null && subtitleFpsHint != null && videoFps in 15.0..65.0 && subtitleFpsHint in 15.0..65.0) {
            if (needsScaling(videoFps, subtitleFpsHint)) {
                fpsScale = subtitleFpsHint / videoFps
                fpsNote = "FPS scaled (${String.format("%.3f", subtitleFpsHint)} -> ${String.format("%.3f", videoFps)})"
            }
        }

        val scaledCues = if (abs(fpsScale - 1.0) > 0.0005) {
            rawCues.map {
                it.copy(
                    startMs = (it.startMs * fpsScale).toLong(),
                    endMs = (it.endMs * fpsScale).toLong()
                )
            }
        } else {
            rawCues
        }

        // Pick an analysis window that actually contains subtitle dialogue
        val firstCueMs = scaledCues.first().startMs
        val preferredStart = when {
            currentPositionMs > 15_000L && scaledCues.any { it.startMs in currentPositionMs..(currentPositionMs + 60_000L) } ->
                (currentPositionMs - 20_000L).coerceAtLeast(0L)
            else -> (firstCueMs - 10_000L).coerceAtLeast(0L)
        }
        val windowStartMs = if (durationMs > 0L) {
            preferredStart.coerceAtMost((durationMs - 60_000L).coerceAtLeast(0L))
        } else {
            preferredStart
        }

        val isNetworkStream = videoUri.scheme.equals("http", true) ||
            videoUri.scheme.equals("https", true) ||
            videoUri.scheme.equals("rtsp", true)

        if (isNetworkStream) {
            val outFile = if (abs(fpsScale - 1.0) > 0.0005) {
                val dest = File(srtFile.parentFile, srtFile.nameWithoutExtension + "_fps.srt")
                SrtParser.writeCalibratedSrt(rawCues, 0L, fpsScale, dest)
            } else null

            return@withContext CalibrationResult(
                offsetMs = 0L,
                fpsScale = fpsScale,
                confidencePercent = if (outFile != null) 75 else 0,
                summary = if (outFile != null) "$fpsNote applied. Use Hear & Tap for live streams."
                else "Audio scan works on local files; use 1-Tap Hear & Sync for network streams.",
                calibratedFile = outFile
            )
        }

        // Layer 2: Audio VAD extraction & cross-correlation
        onProgress("Decoding audio speech envelope...")
        val numBins = (ANALYSIS_WINDOW_MS / BIN_MS).toInt()
        val audioActivity = extractAudioSpeechEnvelope(
            context = context,
            uri = videoUri,
            startMs = windowStartMs,
            durationMs = ANALYSIS_WINDOW_MS,
            numBins = numBins
        )

        if (audioActivity == null || audioActivity.all { it == 0f }) {
            val outFile = if (abs(fpsScale - 1.0) > 0.0005) {
                val dest = File(srtFile.parentFile, srtFile.nameWithoutExtension + "_calibrated.srt")
                SrtParser.writeCalibratedSrt(rawCues, 0L, fpsScale, dest)
            } else null
            return@withContext CalibrationResult(
                offsetMs = 0L,
                fpsScale = fpsScale,
                confidencePercent = if (outFile != null) 65 else 0,
                summary = if (outFile != null) "$fpsNote applied (audio codec unsupported by MediaCodec)."
                else "Audio track uses a VLC-only codec (e.g., DTS/AC3). Use 1-Tap Hear & Sync below.",
                calibratedFile = outFile
            )
        }

        onProgress("Cross-correlating dialogue timing...")
        val subtitleActivity = buildSubtitleActivityVector(scaledCues, windowStartMs, numBins)
        val (bestLagBins, confidence) = findBestLag(audioActivity, subtitleActivity)
        if (confidence == 0) return@withContext CalibrationResult(
            0L, 1.0, 0, "Inconclusive audio match. Current timing kept.", null
        )
        val bestOffsetMs = bestLagBins * BIN_MS

        // Only write a baked SRT file if FPS scaling was needed; otherwise return offset for instant spuDelay or baking
        val calibratedFile = if (abs(fpsScale - 1.0) > 0.0005 || abs(bestOffsetMs) >= 100L) {
            val dest = File.createTempFile("synced_", ".srt", srtFile.parentFile)
            SrtParser.writeCalibratedSrt(rawCues, bestOffsetMs, fpsScale, dest)
        } else {
            null
        }

        val sign = if (bestOffsetMs >= 0) "+" else ""
        val secStr = String.format("%s%.1fs", sign, bestOffsetMs / 1000.0)
        val summary = buildString {
            append("Auto-calibrated: $secStr ($confidence% match)")
            if (fpsNote.isNotBlank()) append(" • $fpsNote")
        }

        CalibrationResult(
            offsetMs = bestOffsetMs,
            fpsScale = fpsScale,
            confidencePercent = confidence,
            summary = summary,
            calibratedFile = calibratedFile
        )
    }

    /**
     * Layer 3: Instant 1-tap calibration when the user taps a dialogue cue right as they hear it.
     */
    fun computeManualSyncOffset(currentVideoPositionMs: Long, spokenCue: SubtitleCue): Long {
        return currentVideoPositionMs - spokenCue.startMs
    }

    private fun buildSubtitleActivityVector(
        cues: List<SubtitleCue>,
        windowStartMs: Long,
        numBins: Int
    ): FloatArray {
        val vec = FloatArray(numBins)
        val windowEndMs = windowStartMs + numBins * BIN_MS
        for (cue in cues) {
            if (cue.endMs < windowStartMs || cue.startMs > windowEndMs) continue
            val sBin = ((cue.startMs - windowStartMs) / BIN_MS).toInt().coerceIn(0, numBins - 1)
            val eBin = ((cue.endMs - windowStartMs) / BIN_MS).toInt().coerceIn(0, numBins - 1)
            for (b in sBin..eBin) {
                vec[b] = 1f
            }
        }
        return vec
    }

    /**
     * Normalized cross-correlation across lags in [-MAX_LAG_BINS .. +MAX_LAG_BINS].
     * Positive lag means subtitles need to shift LATER (+ms) to align with audio.
     */
    internal fun needsScaling(video: Double, subtitle: Double): Boolean =
        video in 15.0..65.0 && subtitle in 15.0..65.0 && abs(subtitle / video - 1.0) > 0.0005

    internal fun findBestLag(audio: FloatArray, sub: FloatArray): Pair<Int, Int> {
        val n = minOf(audio.size, sub.size)
        if (n < 100) return 0 to 0
        val radius = minOf(MAX_LAG_BINS, n / 4)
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
        val second = scores.indices.filter { abs(it - radius - best) > 10 }.maxOf { scores[it] }
        if (peak < 0.30 || peak - second < 0.05) return 0 to 0
        return best to (100 * peak).toInt().coerceIn(1, 100)
    }

    /**
     * Extracts a lightweight 100ms speech-activity envelope directly from the video's audio track
     * using Android's MediaExtractor + MediaCodec.
     */
    private fun extractAudioSpeechEnvelope(
        context: Context,
        uri: Uri,
        startMs: Long,
        durationMs: Long,
        numBins: Int
    ): FloatArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null

            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || audioFormat == null) return null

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
                        if (bin in 0 until numBins) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            // 16-bit PCM RMS sample estimate (stride 4 bytes for speed)
                            var sumSq = 0.0
                            var samples = 0
                            while (outBuf.remaining() >= 2) {
                                val lo = outBuf.get().toInt() and 0xFF
                                val hi = outBuf.get().toInt()
                                val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
                                sumSq += sample * sample
                                samples++
                                if (outBuf.remaining() >= 6) {
                                    outBuf.position(outBuf.position() + 4)
                                }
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
            val rms = FloatArray(numBins) { i ->
                if (binCounts[i] > 0) (binEnergy[i] / binCounts[i]).toFloat() else 0f
            }
            val sortedNonZero = rms.filter { it > 0.001f }.sorted()
            if (sortedNonZero.isEmpty()) return null

            val noiseFloor = sortedNonZero[(sortedNonZero.size * 0.25).toInt()]
            val speechPeak = sortedNonZero[(sortedNonZero.size * 0.85).toInt()].coerceAtLeast(noiseFloor + 0.01f)
            val threshold = noiseFloor + (speechPeak - noiseFloor) * 0.28f

            FloatArray(numBins) { i ->
                if (rms[i] > threshold) {
                    ((rms[i] - threshold) / (speechPeak - threshold)).coerceIn(0.2f, 1.0f)
                } else {
                    0f
                }
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }
}
