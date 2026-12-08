package com.example.data.media

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer as AndroidMediaMuxer
import com.example.domain.model.DubbedAudioSegment
import com.example.domain.model.VietDubException
import com.example.domain.provider.MediaMuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class AndroidNativeMediaMuxer : MediaMuxer {

    override val id: String = "android_native_media_muxer"
    override val displayName: String = "Ghép lồng tiếng MP4 trực tiếp trên máy (MediaCodec)"
    override val isReady: Boolean = true

    override suspend fun muxDubbedVideo(
        videoPath: String,
        originalAudioVolume: Float,
        dubbedAudioVolume: Float,
        duckingReleaseMs: Long,
        segments: List<DubbedAudioSegment>,
        outputPath: String,
        onProgress: (Float) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val sourceFile = File(videoPath)
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            throw VietDubException.ExtractorFailed("Không tìm thấy tệp video gốc để ghép lồng tiếng.")
        }

        val outFile = File(outputPath)
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()

        val tempDir = File(outFile.parentFile, "mux_tmp_${System.currentTimeMillis()}").apply { mkdirs() }
        val origPcmFile = File(tempDir, "orig.pcm")
        val mixedPcmFile = File(tempDir, "mixed.pcm")

        try {
            onProgress(0.02f)
            val probe = probeSourceVideo(videoPath)
            if (probe.videoTrackIndex < 0) {
                throw VietDubException.ExtractorFailed("Tệp nguồn không chứa luồng hình ảnh hợp lệ.")
            }

            // Bỏ qua giải mã âm thanh gốc nếu không có track audio hoặc người dùng tắt âm gốc (0%)
            val safeOrigVolume = originalAudioVolume.coerceIn(0f, 1f)
            val origSampleCount: Long = if (probe.audioTrackIndex >= 0 && safeOrigVolume > 0.001f) {
                decodeAudioTrackToMonoPcm(
                    videoPath = videoPath,
                    audioTrackIndex = probe.audioTrackIndex,
                    durationUs = probe.durationUs,
                    outPcmFile = origPcmFile,
                    onProgress = { p -> onProgress(0.02f + p * 0.33f) },
                )
            } else {
                onProgress(0.35f)
                0L
            }

            currentCoroutineContext().ensureActive()

            val videoDurationSamples = if (probe.durationUs > 0L) {
                (probe.durationUs * TARGET_SAMPLE_RATE) / 1_000_000L
            } else {
                0L
            }
            val maxSegmentEndMs = segments.maxOfOrNull { it.endMs } ?: 0L
            val segmentSamples = (maxSegmentEndMs * TARGET_SAMPLE_RATE) / 1000L + TARGET_SAMPLE_RATE
            val totalSamples = max(max(origSampleCount, videoDurationSamples), segmentSamples)
                .coerceAtLeast(TARGET_SAMPLE_RATE.toLong())

            mixAudioTimeline(
                origPcmFile = if (origPcmFile.exists()) origPcmFile else null,
                totalSamples = totalSamples,
                segments = segments,
                originalVolumeDucked = safeOrigVolume,
                dubbedVolume = dubbedAudioVolume.coerceIn(0f, 2f),
                duckingReleaseMs = duckingReleaseMs.coerceAtLeast(100L),
                mixedPcmFile = mixedPcmFile,
                onProgress = { p -> onProgress(0.35f + p * 0.30f) },
            )

            currentCoroutineContext().ensureActive()

            encodeAndMuxMp4(
                videoPath = videoPath,
                videoTrackIndex = probe.videoTrackIndex,
                mixedPcmFile = mixedPcmFile,
                totalSamples = totalSamples,
                outputPath = outFile.absolutePath,
                onProgress = { p -> onProgress(0.65f + p * 0.35f) },
            )

            if (!outFile.exists() || outFile.length() == 0L) {
                throw VietDubException.ExtractorFailed("Xuất video MP4 thất bại (tệp đầu ra trống).")
            }

            onProgress(1.0f)
            outFile.absolutePath
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private data class SourceProbe(
        val videoTrackIndex: Int,
        val audioTrackIndex: Int,
        val durationUs: Long,
    )

    private fun probeSourceVideo(videoPath: String): SourceProbe {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(videoPath)
            var videoIdx = -1
            var audioIdx = -1
            var durationUs = 0L
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    durationUs = max(durationUs, format.getLong(MediaFormat.KEY_DURATION))
                }
                if (videoIdx < 0 && mime.startsWith("video/")) {
                    videoIdx = i
                } else if (audioIdx < 0 && mime.startsWith("audio/")) {
                    audioIdx = i
                }
            }
            SourceProbe(videoIdx, audioIdx, durationUs)
        } finally {
            runCatching { extractor.release() }
        }
    }

    private suspend fun decodeAudioTrackToMonoPcm(
        videoPath: String,
        audioTrackIndex: Int,
        durationUs: Long,
        outPcmFile: File,
        onProgress: (Float) -> Unit,
    ): Long {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var writtenSamples = 0L

        try {
            extractor.setDataSource(videoPath)
            extractor.selectTrack(audioTrackIndex)
            val inputFormat = extractor.getTrackFormat(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: return 0L

            var srcSampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                TARGET_SAMPLE_RATE
            }
            var srcChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }

            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var reusableChunk = ByteArray(16384)
            var reusableWriteBuf = ByteArray(32768)
            val outStream = BufferedOutputStream(FileOutputStream(outPcmFile), 131072)

            outStream.use { bos ->
                while (!outputDone) {
                    currentCoroutineContext().ensureActive()

                    while (!inputDone) {
                        val inIdx = decoder.dequeueInputBuffer(0L)
                        if (inIdx < 0) break
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(
                                inIdx,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            val pts = extractor.sampleTime
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                            if (durationUs > 0L && pts > 0L) {
                                onProgress((pts.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                    }

                    var firstWait = true
                    while (!outputDone) {
                        val outIdx = decoder.dequeueOutputBuffer(bufferInfo, if (firstWait) 2_000L else 0L)
                        firstWait = false
                        when {
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                val newFmt = decoder.outputFormat
                                if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                    srcSampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                }
                                if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                    srcChannels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                }
                            }
                            outIdx >= 0 -> {
                                if (bufferInfo.size > 0) {
                                    val outBuf = decoder.getOutputBuffer(outIdx)!!
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                    if (reusableChunk.size < bufferInfo.size) {
                                        reusableChunk = ByteArray(bufferInfo.size)
                                    }
                                    outBuf.get(reusableChunk, 0, bufferInfo.size)

                                    val monoShorts = pcmBytesToMonoResampled(
                                        bytes = reusableChunk,
                                        byteLen = bufferInfo.size,
                                        srcSampleRate = srcSampleRate,
                                        srcChannels = srcChannels,
                                        targetSampleRate = TARGET_SAMPLE_RATE,
                                    )
                                    val neededBytes = monoShorts.size * 2
                                    if (reusableWriteBuf.size < neededBytes) {
                                        reusableWriteBuf = ByteArray(neededBytes)
                                    }
                                    writeShortsLittleEndian(bos, monoShorts, reusableWriteBuf)
                                    writtenSamples += monoShorts.size
                                }
                                decoder.releaseOutputBuffer(outIdx, false)
                                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                    outputDone = true
                                }
                            }
                            else -> break
                        }
                    }
                }
            }
            return writtenSamples
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private data class LoadedSegment(
        val startSample: Long,
        val samples: ShortArray,
    ) {
        val endSample: Long get() = startSample + samples.size
    }

    private suspend fun mixAudioTimeline(
        origPcmFile: File?,
        totalSamples: Long,
        segments: List<DubbedAudioSegment>,
        originalVolumeDucked: Float,
        dubbedVolume: Float,
        duckingReleaseMs: Long,
        mixedPcmFile: File,
        onProgress: (Float) -> Unit,
    ) {
        val loadedSegments = mutableListOf<LoadedSegment>()
        var previousEndSample = 0L
        val sortedSegments = segments.sortedBy { it.startMs }

        for ((idx, seg) in sortedSegments.withIndex()) {
            currentCoroutineContext().ensureActive()
            val wavShorts = readWavToMonoResampled(File(seg.audioFilePath), TARGET_SAMPLE_RATE)
            if (wavShorts.isNotEmpty()) {
                val desiredStart = (seg.startMs.coerceAtLeast(0L) * TARGET_SAMPLE_RATE) / 1000L
                val actualStart = max(desiredStart, previousEndSample)
                loadedSegments.add(LoadedSegment(actualStart, wavShorts))
                previousEndSample = actualStart + wavShorts.size
            }
            if (sortedSegments.isNotEmpty()) {
                onProgress(0.25f * (idx + 1).toFloat() / sortedSegments.size.toFloat())
            }
        }

        val effectiveTotalSamples = max(totalSamples, previousEndSample + TARGET_SAMPLE_RATE / 4)
        val releaseSamples = (duckingReleaseMs * TARGET_SAMPLE_RATE) / 1000L
        val attackSamples = (80L * TARGET_SAMPLE_RATE) / 1000L

        val chunkSize = 88200 // ~2 giây mỗi lần đọc/ghi để giảm overhead I/O
        val origBuf = ByteArray(chunkSize * 2)
        val outBuf = ByteArray(chunkSize * 2)
        val duckFactors = FloatArray(chunkSize)
        val dubSums = FloatArray(chunkSize)

        val origStream = origPcmFile?.let { BufferedInputStream(FileInputStream(it), 131072) }
        val mixedStream = BufferedOutputStream(FileOutputStream(mixedPcmFile), 131072)

        origStream.use { ois ->
            mixedStream.use { mos ->
                var cursor = 0L
                while (cursor < effectiveTotalSamples) {
                    currentCoroutineContext().ensureActive()
                    val count = min(chunkSize.toLong(), effectiveTotalSamples - cursor).toInt()
                    val bytesNeeded = count * 2

                    var readTotal = 0
                    if (ois != null) {
                        while (readTotal < bytesNeeded) {
                            val r = ois.read(origBuf, readTotal, bytesNeeded - readTotal)
                            if (r <= 0) break
                            readTotal += r
                        }
                    }
                    if (readTotal < bytesNeeded) {
                        origBuf.fill(0, readTotal, bytesNeeded)
                    }

                    val windowStart = cursor - releaseSamples
                    val windowEnd = cursor + count + attackSamples
                    val activeSegs = loadedSegments.filter { seg ->
                        seg.endSample >= windowStart && seg.startSample <= windowEnd
                    }

                    if (activeSegs.isEmpty()) {
                        // Đường nhanh: không có đoạn lồng tiếng nào trong khung này -> ghi thẳng origBuf
                        mos.write(origBuf, 0, bytesNeeded)
                    } else {
                        duckFactors.fill(1.0f, 0, count)
                        dubSums.fill(0f, 0, count)

                        // Tính theo từng đoạn thay vì kiểm tra tất cả đoạn trên từng mẫu
                        for (seg in activeSegs) {
                            // 1. Vùng attack (giảm dần âm gốc trước khi câu lồng bắt đầu)
                            val attStartGlobal = max(cursor, seg.startSample - attackSamples)
                            val attEndGlobal = min(cursor + count, seg.startSample)
                            if (attStartGlobal < attEndGlobal) {
                                val iStart = (attStartGlobal - cursor).toInt()
                                val iEnd = (attEndGlobal - cursor).toInt()
                                val invAttack = (1f - originalVolumeDucked) / attackSamples.toFloat()
                                for (i in iStart until iEnd) {
                                    val ramp = originalVolumeDucked + (seg.startSample - (cursor + i)).toFloat() * invAttack
                                    if (ramp < duckFactors[i]) duckFactors[i] = ramp
                                }
                            }

                            // 2. Vùng đang đọc lồng tiếng
                            val segStartGlobal = max(cursor, seg.startSample)
                            val segEndGlobal = min(cursor + count, seg.endSample)
                            if (segStartGlobal < segEndGlobal) {
                                val iStart = (segStartGlobal - cursor).toInt()
                                val iEnd = (segEndGlobal - cursor).toInt()
                                var segOffset = (segStartGlobal - seg.startSample).toInt()
                                val segSamples = seg.samples
                                for (i in iStart until iEnd) {
                                    dubSums[i] += segSamples[segOffset++].toFloat()
                                    if (originalVolumeDucked < duckFactors[i]) duckFactors[i] = originalVolumeDucked
                                }
                            }

                            // 3. Vùng release (tăng dần âm gốc sau khi câu lồng kết thúc)
                            val relStartGlobal = max(cursor, seg.endSample)
                            val relEndGlobal = min(cursor + count, seg.endSample + releaseSamples)
                            if (relStartGlobal < relEndGlobal) {
                                val iStart = (relStartGlobal - cursor).toInt()
                                val iEnd = (relEndGlobal - cursor).toInt()
                                val invRelease = (1f - originalVolumeDucked) / releaseSamples.toFloat()
                                for (i in iStart until iEnd) {
                                    val ramp = originalVolumeDucked + ((cursor + i) - seg.endSample).toFloat() * invRelease
                                    if (ramp < duckFactors[i]) duckFactors[i] = ramp
                                }
                            }
                        }

                        for (i in 0 until count) {
                            val bIdx = i shl 1
                            val lo = origBuf[bIdx].toInt() and 0xFF
                            val hi = origBuf[bIdx + 1].toInt()
                            val origSample = (hi shl 8) or lo
                            val mixedFloat = origSample * duckFactors[i] + dubSums[i] * dubbedVolume
                            val clamped = mixedFloat.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                            outBuf[bIdx] = (clamped and 0xFF).toByte()
                            outBuf[bIdx + 1] = ((clamped shr 8) and 0xFF).toByte()
                        }
                        mos.write(outBuf, 0, bytesNeeded)
                    }

                    cursor += count
                    onProgress(0.25f + 0.75f * (cursor.toFloat() / effectiveTotalSamples.toFloat()).coerceIn(0f, 1f))
                }
            }
        }
    }

    private suspend fun encodeAndMuxMp4(
        videoPath: String,
        videoTrackIndex: Int,
        mixedPcmFile: File,
        totalSamples: Long,
        outputPath: String,
        onProgress: (Float) -> Unit,
    ) {
        val extractor = MediaExtractor()
        var encoder: MediaCodec? = null
        var muxer: AndroidMediaMuxer? = null
        var muxerStarted = false

        try {
            extractor.setDataSource(videoPath)
            extractor.selectTrack(videoTrackIndex)
            val videoFormat = extractor.getTrackFormat(videoTrackIndex)

            val audioFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                TARGET_SAMPLE_RATE,
                1,
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, TARGET_AAC_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            muxer = AndroidMediaMuxer(outputPath, AndroidMediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                runCatching {
                    muxer.setOrientationHint(videoFormat.getInteger(MediaFormat.KEY_ROTATION))
                }
            }
            val muxVideoTrack = muxer.addTrack(videoFormat)
            var muxAudioTrack = -1

            val pcmStream = BufferedInputStream(FileInputStream(mixedPcmFile), 131072)
            val pcmReadBuf = ByteArray(16384)
            val encInfo = MediaCodec.BufferInfo()
            var pcmDone = false
            var encDone = false
            var samplesEncoded = 0L

            val tempAacFile = File(mixedPcmFile.parentFile, "encoded.aac_frames")
            val frameMeta = mutableListOf<Triple<Int, Long, Int>>()
            var encodedAudioFormat: MediaFormat? = null
            var reusableEncOut = ByteArray(8192)

            BufferedOutputStream(FileOutputStream(tempAacFile), 131072).use { aacOut ->
                pcmStream.use { pis ->
                    while (!encDone) {
                        currentCoroutineContext().ensureActive()

                        while (!pcmDone) {
                            val inIdx = encoder.dequeueInputBuffer(0L)
                            if (inIdx < 0) break
                            val inBuf = encoder.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            val maxBytes = min(inBuf.capacity(), pcmReadBuf.size)
                            val read = pis.read(pcmReadBuf, 0, maxBytes)
                            if (read <= 0) {
                                encoder.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    (samplesEncoded * 1_000_000L) / TARGET_SAMPLE_RATE,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                pcmDone = true
                            } else {
                                inBuf.put(pcmReadBuf, 0, read)
                                val ptsUs = (samplesEncoded * 1_000_000L) / TARGET_SAMPLE_RATE
                                encoder.queueInputBuffer(inIdx, 0, read, ptsUs, 0)
                                samplesEncoded += (read / 2)
                                if (totalSamples > 0L) {
                                    onProgress(0.6f * (samplesEncoded.toFloat() / totalSamples.toFloat()).coerceIn(0f, 1f))
                                }
                            }
                        }

                        var firstWait = true
                        while (!encDone) {
                            val outIdx = encoder.dequeueOutputBuffer(encInfo, if (firstWait) 2_000L else 0L)
                            firstWait = false
                            when {
                                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                    encodedAudioFormat = encoder.outputFormat
                                }
                                outIdx >= 0 -> {
                                    val isConfig = (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                                    if (!isConfig && encInfo.size > 0) {
                                        val outBuf = encoder.getOutputBuffer(outIdx)!!
                                        outBuf.position(encInfo.offset)
                                        outBuf.limit(encInfo.offset + encInfo.size)
                                        if (reusableEncOut.size < encInfo.size) {
                                            reusableEncOut = ByteArray(encInfo.size)
                                        }
                                        outBuf.get(reusableEncOut, 0, encInfo.size)
                                        aacOut.write(reusableEncOut, 0, encInfo.size)
                                        frameMeta.add(Triple(encInfo.size, encInfo.presentationTimeUs, encInfo.flags))
                                    }
                                    encoder.releaseOutputBuffer(outIdx, false)
                                    if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                        encDone = true
                                    }
                                }
                                else -> break
                            }
                        }
                    }
                }
            }

            val finalAudioFormat = encodedAudioFormat
                ?: throw VietDubException.ExtractorFailed("Không thể khởi tạo định dạng âm thanh AAC.")

            muxAudioTrack = muxer.addTrack(finalAudioFormat)
            muxer.start()
            muxerStarted = true

            val maxVideoBufSize = if (videoFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                videoFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(512 * 1024)
            } else {
                1024 * 1024
            }
            val videoBuf = ByteBuffer.allocate(maxVideoBufSize)
            val videoInfo = MediaCodec.BufferInfo()
            var videoFrameCount = 0
            while (true) {
                if ((videoFrameCount++ and 63) == 0) {
                    currentCoroutineContext().ensureActive()
                }
                videoBuf.clear()
                val sampleSize = extractor.readSampleData(videoBuf, 0)
                if (sampleSize < 0) break
                videoInfo.offset = 0
                videoInfo.size = sampleSize
                videoInfo.presentationTimeUs = extractor.sampleTime
                val extractorFlags = extractor.sampleFlags
                var muxFlags = 0
                if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                    muxFlags = muxFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                }
                if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
                    muxFlags = muxFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
                }
                videoInfo.flags = muxFlags
                muxer.writeSampleData(muxVideoTrack, videoBuf, videoInfo)
                extractor.advance()
            }
            onProgress(0.85f)

            BufferedInputStream(FileInputStream(tempAacFile), 131072).use { aacIn ->
                val aacBuf = ByteBuffer.allocate(65536)
                val aacInfo = MediaCodec.BufferInfo()
                var lastPts = -1L
                var frameBytes = ByteArray(8192)
                var aacFrameCount = 0
                for ((size, ptsUs, flags) in frameMeta) {
                    if ((aacFrameCount++ and 63) == 0) {
                        currentCoroutineContext().ensureActive()
                    }
                    if (frameBytes.size < size) {
                        frameBytes = ByteArray(size)
                    }
                    var read = 0
                    while (read < size) {
                        val r = aacIn.read(frameBytes, read, size - read)
                        if (r <= 0) break
                        read += r
                    }
                    if (read == size) {
                        aacBuf.clear()
                        aacBuf.put(frameBytes, 0, size)
                        aacBuf.flip()
                        aacInfo.offset = 0
                        aacInfo.size = size
                        val monotonicPts = if (ptsUs <= lastPts) lastPts + 1L else ptsUs
                        lastPts = monotonicPts
                        aacInfo.presentationTimeUs = monotonicPts
                        aacInfo.flags = flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
                        muxer.writeSampleData(muxAudioTrack, aacBuf, aacInfo)
                    }
                }
            }
            onProgress(1.0f)
        } finally {
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { extractor.release() }
            if (muxerStarted) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
        }
    }

    private fun readWavToMonoResampled(file: File, targetSampleRate: Int): ShortArray {
        if (!file.exists() || file.length() <= 44L) return ShortArray(0)
        val bytes = file.readBytes()
        if (bytes.size < 44) return ShortArray(0)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        if (bytes[0] != 'R'.code.toByte() || bytes[1] != 'I'.code.toByte() ||
            bytes[2] != 'F'.code.toByte() || bytes[3] != 'F'.code.toByte()
        ) {
            return ShortArray(0)
        }

        var channels = 1
        var sampleRate = 22050
        var bitsPerSample = 16
        var dataOffset = -1
        var dataSize = 0

        var pos = 12
        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = bb.getInt(pos + 4)
            val payloadStart = pos + 8
            if (chunkId == "fmt " && payloadStart + 16 <= bytes.size) {
                channels = bb.getShort(payloadStart + 2).toInt().coerceAtLeast(1)
                sampleRate = bb.getInt(payloadStart + 4).coerceAtLeast(8000)
                bitsPerSample = bb.getShort(payloadStart + 14).toInt().coerceAtLeast(8)
            } else if (chunkId == "data") {
                dataOffset = payloadStart
                dataSize = min(chunkSize.coerceAtLeast(0), bytes.size - payloadStart)
                break
            }
            if (chunkSize < 0) break
            pos = payloadStart + chunkSize + (chunkSize and 1)
        }

        if (dataOffset < 0 || dataSize <= 0) return ShortArray(0)

        val pcmBytes = if (bitsPerSample == 16) {
            bytes.copyOfRange(dataOffset, dataOffset + dataSize)
        } else {
            val out = ByteArray(dataSize * 2)
            for (i in 0 until dataSize) {
                val sample16 = ((bytes[dataOffset + i].toInt() and 0xFF) - 128) shl 8
                out[i * 2] = (sample16 and 0xFF).toByte()
                out[i * 2 + 1] = ((sample16 shr 8) and 0xFF).toByte()
            }
            out
        }

        return pcmBytesToMonoResampled(
            bytes = pcmBytes,
            byteLen = pcmBytes.size,
            srcSampleRate = sampleRate,
            srcChannels = channels,
            targetSampleRate = targetSampleRate,
        )
    }

    private fun pcmBytesToMonoResampled(
        bytes: ByteArray,
        byteLen: Int,
        srcSampleRate: Int,
        srcChannels: Int,
        targetSampleRate: Int,
    ): ShortArray {
        val safeChannels = srcChannels.coerceAtLeast(1)
        val totalShorts = byteLen / 2
        val frameCount = totalShorts / safeChannels
        if (frameCount <= 0) return ShortArray(0)

        val mono = ShortArray(frameCount)
        val bb = ByteBuffer.wrap(bytes, 0, byteLen).order(ByteOrder.LITTLE_ENDIAN)
        if (safeChannels == 1) {
            bb.asShortBuffer().get(mono, 0, frameCount)
        } else {
            for (i in 0 until frameCount) {
                var sum = 0
                for (c in 0 until safeChannels) {
                    sum += bb.getShort((i * safeChannels + c) * 2).toInt()
                }
                mono[i] = (sum / safeChannels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }

        if (srcSampleRate == targetSampleRate || srcSampleRate <= 0) {
            return mono
        }

        val ratio = srcSampleRate.toDouble() / targetSampleRate.toDouble()
        val outLen = max(1, (frameCount / ratio).roundToInt())
        val resampled = ShortArray(outLen)
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, frameCount - 1)
            val idx1 = min(idx0 + 1, frameCount - 1)
            val frac = srcPos - idx0
            val sample = mono[idx0] * (1.0 - frac) + mono[idx1] * frac
            resampled[i] = sample.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return resampled
    }

    private fun writeShortsLittleEndian(out: BufferedOutputStream, shorts: ShortArray, buf: ByteArray) {
        val needed = shorts.size * 2
        for (i in shorts.indices) {
            val v = shorts[i].toInt()
            val bIdx = i shl 1
            buf[bIdx] = (v and 0xFF).toByte()
            buf[bIdx + 1] = ((v shr 8) and 0xFF).toByte()
        }
        out.write(buf, 0, needed)
    }

    companion object {
        const val TARGET_SAMPLE_RATE = 44100
        const val TARGET_AAC_BITRATE = 128_000
    }
}
