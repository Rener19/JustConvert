package com.justconvert.app.data

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat as AndroidMediaFormat
import android.media.MediaMuxer
import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.MPEGMode
import de.sciss.jump3r.mp3.Parse
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.VbrMode
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
 * Lightweight native Android media processor replacing the 156 MB bundled FFmpeg binary:
 * - Lossless MP4 merging via Android MediaExtractor + MediaMuxer (0 bytes added)
 * - 320 kbps MP3 conversion via Android MediaCodec decoder + pure-JVM jump3r LAME encoder (~345 KB)
 */
object NativeMediaProcessor {

    data class TrackInfo(
        val hasVideo: Boolean,
        val hasAudio: Boolean,
    )

    fun inspectFile(file: File): TrackInfo {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            var hasVideo = false
            var hasAudio = false
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(AndroidMediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) hasVideo = true
                if (mime.startsWith("audio/")) hasAudio = true
            }
            TrackInfo(hasVideo = hasVideo, hasAudio = hasAudio)
        } catch (_: Exception) {
            TrackInfo(hasVideo = false, hasAudio = false)
        } finally {
            runCatching { extractor.release() }
        }
    }

    suspend fun mergeToMp4(
        videoFile: File,
        audioFile: File,
        outputMp4: File,
        onProgress: (Float) -> Unit = {},
    ) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            val videoTrackIdx = findTrack(videoExtractor, "video/")
                ?: throw IllegalStateException("No video track found in downloaded media.")
            val audioTrackIdx = findTrack(audioExtractor, "audio/")
                ?: throw IllegalStateException("No audio track found in downloaded audio.")

            videoExtractor.selectTrack(videoTrackIdx)
            audioExtractor.selectTrack(audioTrackIdx)

            val videoFormat = videoExtractor.getTrackFormat(videoTrackIdx)
            val audioFormat = audioExtractor.getTrackFormat(audioTrackIdx)

            val videoDurationUs = videoFormat.getLongOrDefault(AndroidMediaFormat.KEY_DURATION, 0L)
            val audioDurationUs = audioFormat.getLongOrDefault(AndroidMediaFormat.KEY_DURATION, 0L)
            val totalDurationUs = maxOf(videoDurationUs, audioDurationUs, 1L)

            if (outputMp4.exists()) outputMp4.delete()
            muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val rotation = if (videoFormat.containsKey(AndroidMediaFormat.KEY_ROTATION)) {
                videoFormat.getInteger(AndroidMediaFormat.KEY_ROTATION)
            } else {
                0
            }
            if (rotation != 0) {
                muxer.setOrientationHint(rotation)
            }

            val outVideoTrack = muxer.addTrack(videoFormat)
            val outAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()
            muxerStarted = true

            val maxInput = maxOf(
                videoFormat.getIntOrDefault(AndroidMediaFormat.KEY_MAX_INPUT_SIZE, 1024 * 1024),
                audioFormat.getIntOrDefault(AndroidMediaFormat.KEY_MAX_INPUT_SIZE, 256 * 1024),
                1024 * 1024,
            ).coerceAtMost(8 * 1024 * 1024)
            val buffer = ByteBuffer.allocateDirect(maxInput)
            val info = MediaCodec.BufferInfo()

            // Copy video samples (0..75% of merge progress)
            var lastVideoPts = -1L
            var sampleCount = 0
            while (true) {
                if (++sampleCount and 63 == 0) currentCoroutineContext().ensureActive()
                buffer.clear()
                val size = videoExtractor.readSampleData(buffer, 0)
                if (size < 0) break
                val pts = videoExtractor.sampleTime.coerceAtLeast(0L)
                val safePts = if (pts < lastVideoPts) lastVideoPts else pts
                lastVideoPts = safePts
                info.offset = 0
                info.size = size
                info.presentationTimeUs = safePts
                info.flags = mapExtractorFlags(videoExtractor.sampleFlags)
                muxer.writeSampleData(outVideoTrack, buffer, info)
                if (sampleCount and 127 == 0) {
                    onProgress(((safePts.toFloat() / totalDurationUs) * 75f).coerceIn(0f, 75f))
                }
                videoExtractor.advance()
            }

            // Copy audio samples (75..100% of merge progress)
            var lastAudioPts = -1L
            sampleCount = 0
            while (true) {
                if (++sampleCount and 63 == 0) currentCoroutineContext().ensureActive()
                buffer.clear()
                val size = audioExtractor.readSampleData(buffer, 0)
                if (size < 0) break
                val pts = audioExtractor.sampleTime.coerceAtLeast(0L)
                val safePts = if (pts < lastAudioPts) lastAudioPts else pts
                lastAudioPts = safePts
                info.offset = 0
                info.size = size
                info.presentationTimeUs = safePts
                info.flags = mapExtractorFlags(audioExtractor.sampleFlags)
                muxer.writeSampleData(outAudioTrack, buffer, info)
                if (sampleCount and 127 == 0) {
                    onProgress((75f + (safePts.toFloat() / totalDurationUs) * 25f).coerceIn(75f, 99f))
                }
                audioExtractor.advance()
            }

            onProgress(100f)
        } catch (e: Exception) {
            runCatching { if (outputMp4.exists()) outputMp4.delete() }
            throw e
        } finally {
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
            if (muxer != null) {
                if (muxerStarted) {
                    runCatching { muxer.stop() }
                }
                runCatching { muxer.release() }
            }
        }
    }

    suspend fun convertAudioToMp3(
        inputAudio: File,
        outputMp3: File,
        title: String,
        artist: String? = null,
        bitrateKbps: Int = 320,
        onProgress: (Float) -> Unit = {},
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var lameSession: LameMp3Session? = null

        try {
            extractor.setDataSource(inputAudio.absolutePath)
            val audioTrackIdx = findTrack(extractor, "audio/")
                ?: throw IllegalStateException("No audio track found in downloaded file.")
            extractor.selectTrack(audioTrackIdx)

            val trackFormat = extractor.getTrackFormat(audioTrackIdx)
            val mime = trackFormat.getString(AndroidMediaFormat.KEY_MIME)
                ?: throw IllegalStateException("Audio format MIME type is missing.")
            val durationUs = trackFormat.getLongOrDefault(AndroidMediaFormat.KEY_DURATION, 0L).coerceAtLeast(1L)
            var sampleRate = trackFormat.getIntOrDefault(AndroidMediaFormat.KEY_SAMPLE_RATE, 44100)
            var channelCount = trackFormat.getIntOrDefault(AndroidMediaFormat.KEY_CHANNEL_COUNT, 2).coerceIn(1, 2)

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(trackFormat, null, null, 0)
                start()
            }

            if (outputMp3.exists()) outputMp3.delete()
            BufferedOutputStream(FileOutputStream(outputMp3), 64 * 1024).use { out ->
                // Write ID3v2.3 metadata tag header so music players show title & channel
                val id3Header = buildId3v2Header(title, artist)
                if (id3Header.isNotEmpty()) {
                    out.write(id3Header)
                }

                val bufferInfo = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var pcmTemp = ByteArray(16384)
                var lastProgressMs = 0L

                while (!outputDone) {
                    currentCoroutineContext().ensureActive()

                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    sampleSize,
                                    extractor.sampleTime.coerceAtLeast(0L),
                                    0,
                                )
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val fmt = codec.outputFormat
                            sampleRate = fmt.getIntOrDefault(AndroidMediaFormat.KEY_SAMPLE_RATE, sampleRate)
                            channelCount = fmt.getIntOrDefault(AndroidMediaFormat.KEY_CHANNEL_COUNT, channelCount).coerceIn(1, 2)
                        }

                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                if (lameSession == null) {
                                    lameSession = LameMp3Session(
                                        sampleRate = sampleRate,
                                        channels = channelCount,
                                        bitrateKbps = bitrateKbps,
                                    )
                                }
                                if (pcmTemp.size < bufferInfo.size) {
                                    pcmTemp = ByteArray(bufferInfo.size)
                                }
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                outBuf.get(pcmTemp, 0, bufferInfo.size)

                                lameSession.encodePcm16Le(pcmTemp, bufferInfo.size, out)

                                val now = System.currentTimeMillis()
                                if (now - lastProgressMs >= 200L) {
                                    val pct = ((bufferInfo.presentationTimeUs.toFloat() / durationUs) * 99f)
                                        .coerceIn(0f, 99f)
                                    onProgress(pct)
                                    lastProgressMs = now
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }

                lameSession?.flush(out)
                out.flush()
            }

            onProgress(100f)
        } catch (e: Exception) {
            runCatching { if (outputMp3.exists()) outputMp3.delete() }
            throw e
        } finally {
            runCatching { lameSession?.close() }
            runCatching {
                codec?.stop()
                codec?.release()
            }
            runCatching { extractor.release() }
        }
    }

    private fun findTrack(extractor: MediaExtractor, mimePrefix: String): Int? {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(AndroidMediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(mimePrefix)) return i
        }
        return null
    }

    private fun mapExtractorFlags(extractorFlags: Int): Int {
        var flags = 0
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }

    private fun AndroidMediaFormat.getLongOrDefault(key: String, default: Long): Long =
        if (containsKey(key)) runCatching { getLong(key) }.getOrDefault(default) else default

    private fun AndroidMediaFormat.getIntOrDefault(key: String, default: Int): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(default) else default

    private fun buildId3v2Header(title: String, artist: String?): ByteArray {
        val frames = ByteArrayOutputStream()
        fun addTextFrame(id: String, value: String) {
            if (value.isBlank()) return
            val textBytes = value.take(120).toByteArray(StandardCharsets.UTF_8)
            val payloadSize = 1 + textBytes.size
            frames.write(id.toByteArray(StandardCharsets.US_ASCII))
            // ID3v2.3 frame size (4-byte big-endian)
            frames.write((payloadSize ushr 24) and 0xFF)
            frames.write((payloadSize ushr 16) and 0xFF)
            frames.write((payloadSize ushr 8) and 0xFF)
            frames.write(payloadSize and 0xFF)
            frames.write(0) // flags
            frames.write(0)
            frames.write(3) // UTF-8 encoding
            frames.write(textBytes)
        }
        addTextFrame("TIT2", title)
        if (!artist.isNullOrBlank()) {
            addTextFrame("TPE1", artist)
        }
        val frameBytes = frames.toByteArray()
        if (frameBytes.isEmpty()) return ByteArray(0)

        val size = frameBytes.size
        val header = ByteArray(10 + size)
        header[0] = 'I'.code.toByte()
        header[1] = 'D'.code.toByte()
        header[2] = '3'.code.toByte()
        header[3] = 4 // ID3v2.4 (supports UTF-8 encoding byte 3 natively)
        header[4] = 0
        header[5] = 0
        // Syncsafe 28-bit integer size
        header[6] = ((size ushr 21) and 0x7F).toByte()
        header[7] = ((size ushr 14) and 0x7F).toByte()
        header[8] = ((size ushr 7) and 0x7F).toByte()
        header[9] = (size and 0x7F).toByte()
        System.arraycopy(frameBytes, 0, header, 10, size)
        return header
    }

    /**
     * Direct Android-compatible wrapper around jump3r's pure-Java LAME core (avoids javax.sound).
     */
    private class LameMp3Session(
        sampleRate: Int,
        private val channels: Int,
        bitrateKbps: Int,
    ) {
        private val lame = Lame()
        private val gfp = run {
            val ga = GainAnalysis()
            val bs = BitStream()
            val p = Presets()
            val qupvt = QuantizePVT()
            val qu = Quantize()
            val vbr = VBRTag()
            val ver = Version()
            val id3 = ID3Tag()
            val rv = Reservoir()
            val tak = Takehiro()
            val parse = Parse()
            val mpg = MPGLib()
            val intf = Interface()
            val common = Common()

            lame.setModules(ga, bs, p, qupvt, qu, vbr, ver, id3, mpg)
            bs.setModules(ga, mpg, ver, vbr)
            id3.setModules(bs, ver)
            p.setModules(lame)
            qu.setModules(bs, rv, qupvt, tak)
            qupvt.setModules(tak, rv, lame.enc.psy)
            rv.setModules(bs)
            tak.setModules(qupvt)
            vbr.setModules(lame, bs, ver)
            parse.setModules(ver, id3, p)
            mpg.setModules(intf, common)
            intf.setModules(vbr, common)

            lame.lame_init().apply {
                num_channels = channels
                in_samplerate = sampleRate
                out_samplerate = sampleRate
                mode = if (channels == 1) MPEGMode.MONO else MPEGMode.JOINT_STEREO
                VBR = VbrMode.vbr_off
                brate = bitrateKbps
                quality = 5 // Fast high-quality CBR 320 kbps
                bWriteVbrTag = false
                write_id3tag_automatic = false
            }.also { flags ->
                val rc = lame.lame_init_params(flags)
                if (rc < 0) throw IllegalStateException("Failed to initialize MP3 encoder (code $rc)")
            }
        }

        private var left = IntArray(4096)
        private var right = IntArray(4096)
        private var mp3Buf = ByteArray(16384)

        fun encodePcm16Le(pcm: ByteArray, byteLength: Int, out: BufferedOutputStream) {
            val frameBytes = channels * 2
            val samples = byteLength / frameBytes
            if (samples <= 0) return

            if (left.size < samples) {
                left = IntArray(samples)
                right = IntArray(samples)
            }
            val neededMp3 = (samples * 5) / 4 + 7200
            if (mp3Buf.size < neededMp3) {
                mp3Buf = ByteArray(neededMp3)
            }

            if (channels == 1) {
                var off = 0
                for (i in 0 until samples) {
                    val sample32 = ((pcm[off].toInt() and 0xFF) shl 16) or ((pcm[off + 1].toInt() and 0xFF) shl 24)
                    left[i] = sample32
                    right[i] = sample32
                    off += 2
                }
            } else {
                var off = 0
                for (i in 0 until samples) {
                    left[i] = ((pcm[off].toInt() and 0xFF) shl 16) or ((pcm[off + 1].toInt() and 0xFF) shl 24)
                    right[i] = ((pcm[off + 2].toInt() and 0xFF) shl 16) or ((pcm[off + 3].toInt() and 0xFF) shl 24)
                    off += 4
                }
            }

            val encoded = lame.lame_encode_buffer_int(gfp, left, right, samples, mp3Buf, 0, mp3Buf.size)
            if (encoded < 0) {
                throw IllegalStateException("MP3 encoding failed (code $encoded)")
            }
            if (encoded > 0) {
                out.write(mp3Buf, 0, encoded)
            }
        }

        fun flush(out: BufferedOutputStream) {
            val flushed = lame.lame_encode_flush(gfp, mp3Buf, 0, mp3Buf.size)
            if (flushed > 0) {
                out.write(mp3Buf, 0, flushed)
            }
        }

        fun close() {
            lame.lame_close(gfp)
        }
    }
}
