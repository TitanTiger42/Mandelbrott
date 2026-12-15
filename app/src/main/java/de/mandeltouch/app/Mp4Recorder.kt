package de.mandeltouch.app

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Encodes the actual OpenGL drawing surface into an H.264 MP4. */
class Mp4Recorder(private val context: Context, private val width: Int, private val height: Int) {
    private val codec: MediaCodec
    private val muxer: MediaMuxer
    private val outputUri: Uri?
    private val outputFile: File?
    private val descriptor: android.os.ParcelFileDescriptor?
    private var track = -1
    private var muxerStarted = false
    private var stopped = false
    private val info = MediaCodec.BufferInfo()
    private var frameIndex = 0L
    private val frameRate = 15
    private val frameBytes = ByteArray(width * height * 3 / 2)

    init {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "MandelTouch_$stamp.mp4"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MandelTouch")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            outputUri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MP4-Datei konnte nicht angelegt werden")
            descriptor = context.contentResolver.openFileDescriptor(outputUri, "w")
                ?: throw IllegalStateException("MP4-Datei konnte nicht geöffnet werden")
            outputFile = null
            muxer = MediaMuxer(descriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } else {
            outputUri = null
            descriptor = null
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "MandelTouch")
            dir.mkdirs()
            outputFile = File(dir, name)
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }

        val format = MediaFormat.createVideoFormat("video/avc", width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar)
            setInteger(MediaFormat.KEY_BIT_RATE, (width * height * 4).coerceIn(1_500_000, 12_000_000))
            setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        codec = MediaCodec.createEncoderByType("video/avc")
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    /** rgba is OpenGL bottom-up RGBA8888. */
    fun addFrame(rgba: ByteArray) {
        if (stopped || rgba.size < width * height * 4) return
        rgbaToYuv420(rgba, frameBytes)
        val inputIndex = codec.dequeueInputBuffer(0)
        if (inputIndex >= 0) {
            val input = codec.getInputBuffer(inputIndex) ?: return
            input.clear()
            input.put(frameBytes)
            val pts = frameIndex * 1_000_000L / frameRate
            codec.queueInputBuffer(inputIndex, 0, frameBytes.size, pts, 0)
            frameIndex++
        }
        drain(false)
    }

    private fun rgbaToYuv420(src: ByteArray, dst: ByteArray) {
        val frameSize = width * height
        var yIndex = 0
        var uIndex = frameSize
        var vIndex = frameSize + frameSize / 4
        for (y in 0 until height) {
            val sourceY = height - 1 - y
            for (x in 0 until width) {
                val p = (sourceY * width + x) * 4
                val r = src[p].toInt() and 255
                val g = src[p + 1].toInt() and 255
                val b = src[p + 2].toInt() and 255
                val yy = (((66*r + 129*g + 25*b + 128) shr 8) + 16).coerceIn(0,255)
                dst[yIndex++] = yy.toByte()
                if (y % 2 == 0 && x % 2 == 0) {
                    val u = (((-38*r - 74*g + 112*b + 128) shr 8) + 128).coerceIn(0,255)
                    val v = (((112*r - 94*g - 18*b + 128) shr 8) + 128).coerceIn(0,255)
                    dst[uIndex++] = u.toByte()
                    dst[vIndex++] = v.toByte()
                }
            }
        }
    }

    private fun drain(end: Boolean) {
        var idle = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!end || ++idle > 5) return
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    muxerStarted = true
                }
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0 && muxerStarted) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buffer, info)
                    }
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    codec.releaseOutputBuffer(index, false)
                    if (eos) return
                }
            }
        }
    }

    fun finish(): String {
        if (!stopped) {
            stopped = true
            val inputIndex = codec.dequeueInputBuffer(10_000)
            if (inputIndex >= 0) {
                codec.queueInputBuffer(inputIndex, 0, 0, frameIndex * 1_000_000L / frameRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            drain(true)
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            if (muxerStarted) {
                try { muxer.stop() } catch (_: Exception) {}
            }
            muxer.release()
            if (Build.VERSION.SDK_INT >= 29 && outputUri != null) {
                val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                context.contentResolver.update(outputUri, values, null, null)
            }
            descriptor?.close()
        }
        return outputUri?.toString() ?: outputFile?.absolutePath.orEmpty()
    }
}
