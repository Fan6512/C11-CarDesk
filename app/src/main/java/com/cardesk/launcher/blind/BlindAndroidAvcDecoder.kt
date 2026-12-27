package com.cardesk.launcher.blind

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaCodecInfo
import android.media.Image
import java.nio.ByteBuffer

/** Standard Android hardware/software AVC decoder, synchronous, zero-wait buffer operations.
 * Isolated/offline ByteBuffer validation only. The caller must own a worker, not a UI thread.
 * No actual OEM source, native codec Surface, live display permit or permission flow is connected. */
internal class BlindAndroidAvcDecoder(
    // Scoped synchronous ByteBuffer image consumer, used only by the bundled synthetic preview.
    // Image never escapes take(), is closed before releaseOutputBuffer, no render callback.
    private val demoImage: ((Long, Image) -> Unit)? = null,
) : BlindAvcDecodeSession.Backend {
    private var codec: MediaCodec? = null
    private var started = false
    private var closed = false
    private var expectedWidth = 0
    private var expectedHeight = 0

    override fun start(config: BlindAvcPicture.Config) {
        check(!closed && codec == null)
        val instance = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec = instance
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,config.width,config.height)
        format.setByteBuffer("csd-0",ByteBuffer.wrap(config.sps()))
        format.setByteBuffer("csd-1",ByteBuffer.wrap(config.pps()))
        if (demoImage != null) format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        expectedWidth = config.width; expectedHeight = config.height
        instance.configure(format,null,null,0)
        instance.start()
        started = true
    }

    override fun queue(bytes: ByteArray, ptsUs: Long): Boolean {
        check(!closed && started)
        val instance = requireNotNull(codec)
        val index = instance.dequeueInputBuffer(0)
        if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return false
        check(index >= 0)
        val buffer = requireNotNull(instance.getInputBuffer(index))
        buffer.clear()
        check(bytes.size in 1..buffer.remaining())
        buffer.put(bytes)
        instance.queueInputBuffer(index,0,bytes.size,ptsUs,0)
        return true
    }

    override fun take(): BlindAvcDecodeSession.Output? {
        check(!closed && started)
        val instance = requireNotNull(codec)
        val info = MediaCodec.BufferInfo()
        // Format and buffer changes are not decoded frames. Bound work per poll.
        repeat(8) {
            when (val index = instance.dequeueOutputBuffer(info,0)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return null
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> check(geometryMatches(instance.outputFormat))
                MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                else -> {
                    check(index >= 0)
                    try {
                        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) return@repeat
                        // A stream-level notification alone is insufficient: validate the format of
                        // this very output index, even if no format-change event was delivered.
                        check(geometryMatches(instance.getOutputFormat(index)))
                        val buffer = instance.getOutputBuffer(index)
                        val valid = buffer != null && info.offset >= 0 && info.size > 0 &&
                            info.offset >= buffer.position() && info.offset <= buffer.limit() && info.size <= buffer.limit()-info.offset &&
                            (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) == 0
                        if (valid && demoImage != null) {
                            val image = requireNotNull(instance.getOutputImage(index))
                            try { demoImage.invoke(info.presentationTimeUs,image) } finally { image.close() }
                        }
                        return BlindAvcDecodeSession.Output(info.presentationTimeUs,info.size,!valid)
                    } finally { instance.releaseOutputBuffer(index,false) }
                }
            }
        }
        return null
    }

    private fun geometryMatches(format: MediaFormat): Boolean {
        fun read(key: String): Int? = if (format.containsKey(key)) format.getInteger(key) else null
        return BlindAvcOutputGeometry.matches(expectedWidth,expectedHeight,
            read(MediaFormat.KEY_WIDTH),read(MediaFormat.KEY_HEIGHT),read("crop-left"),read("crop-right"),
            read("crop-top"),read("crop-bottom"))
    }

    override fun close() {
        if (closed) return
        closed = true
        val instance = codec; codec = null
        try { if (started) instance?.stop() } finally { instance?.release(); started = false }
    }
}
