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

/** Encodes the OpenGL surface as H.264 MP4 using a device-supported YUV input layout. */
class Mp4Recorder(private val context: Context, private val width: Int, private val height: Int) {
    private val codec: MediaCodec
    private val muxer: MediaMuxer
    private val colorFormat: Int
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
        require(width >= 2 && height >= 2 && width % 2 == 0 && height % 2 == 0) { "Ungültige Videogröße: ${width}x${height}" }
        val encoder = MediaCodec.createEncoderByType("video/avc")
        val caps = encoder.codecInfo.getCapabilitiesForType("video/avc")
        val supported = caps.colorFormats.toSet()
        colorFormat = when {
            supported.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) -> MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            supported.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) -> MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
            supported.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) -> MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
            else -> {
                encoder.release()
                throw IllegalStateException("Der H.264-Encoder unterstützt kein kompatibles YUV420-Format")
            }
        }

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "MandelTouch_$stamp.mp4"
        var createdUri: Uri? = null
        var createdDescriptor: android.os.ParcelFileDescriptor? = null
        var createdFile: File? = null
        lateinit var createdMuxer: MediaMuxer
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MandelTouch")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                createdUri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("MP4-Datei konnte nicht angelegt werden")
                createdDescriptor = context.contentResolver.openFileDescriptor(createdUri, "w")
                    ?: throw IllegalStateException("MP4-Datei konnte nicht geöffnet werden")
                createdMuxer = MediaMuxer(createdDescriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "MandelTouch")
                if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("Videoordner konnte nicht angelegt werden")
                createdFile = File(dir, name)
                createdMuxer = MediaMuxer(createdFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            }
            val format = MediaFormat.createVideoFormat("video/avc", width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
                setInteger(MediaFormat.KEY_BIT_RATE, (width * height * 4).coerceIn(1_500_000, 12_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
        } catch (e: Exception) {
            try { encoder.stop() } catch (_: Exception) {}
            encoder.release()
            try { createdMuxer.release() } catch (_: Exception) {}
            try { createdDescriptor?.close() } catch (_: Exception) {}
            if (createdUri != null) try { context.contentResolver.delete(createdUri, null, null) } catch (_: Exception) {}
            if (createdFile != null) try { createdFile.delete() } catch (_: Exception) {}
            throw e
        }
        codec = encoder
        muxer = createdMuxer
        outputUri = createdUri
        outputFile = createdFile
        descriptor = createdDescriptor
    }

    /** rgba is OpenGL bottom-up RGBA8888. */
    fun addFrame(rgba: ByteArray) {
        if (stopped || rgba.size < width * height * 4) return
        val inputIndex = codec.dequeueInputBuffer(10_000)
        if (inputIndex >= 0) {
            val pts = frameIndex * 1_000_000L / frameRate
            if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) {
                val image = codec.getInputImage(inputIndex)
                    ?: throw IllegalStateException("Encoder-YUV-Bildpuffer fehlt")
                try {
                    rgbaToFlexibleYuv420(rgba, image)
                } finally {
                    image.close()
                }
                codec.queueInputBuffer(inputIndex, 0, frameBytes.size, pts, 0)
            } else {
                rgbaToYuv420(rgba, frameBytes, colorFormat)
                val input = codec.getInputBuffer(inputIndex) ?: throw IllegalStateException("Encoder-Eingabepuffer fehlt")
                input.clear()
                input.put(frameBytes)
                codec.queueInputBuffer(inputIndex, 0, frameBytes.size, pts, 0)
            }
            frameIndex++
        }
        drain(false)
    }

    private fun rgbaToFlexibleYuv420(src: ByteArray, image: android.media.Image) {
        val planes = image.planes
        if (planes.size < 3) throw IllegalStateException("Encoder lieferte weniger als drei YUV-Ebenen")
        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]
        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        val yBase = yBuffer.position()
        val uBase = uBuffer.position()
        val vBase = vBuffer.position()

        for (y in 0 until height) {
            val sourceY = height - 1 - y
            for (x in 0 until width) {
                val p = (sourceY * width + x) * 4
                val r = src[p].toInt() and 255
                val g = src[p + 1].toInt() and 255
                val b = src[p + 2].toInt() and 255
                val yy = (((66*r + 129*g + 25*b + 128) shr 8) + 16).coerceIn(0,255)
                yBuffer.put(yBase + y * yPlane.rowStride + x * yPlane.pixelStride, yy.toByte())
            }
        }

        for (y in 0 until height step 2) {
            val sourceY = height - 1 - y
            for (x in 0 until width step 2) {
                val p = (sourceY * width + x) * 4
                val r = src[p].toInt() and 255
                val g = src[p + 1].toInt() and 255
                val b = src[p + 2].toInt() and 255
                val u = (((-38*r - 74*g + 112*b + 128) shr 8) + 128).coerceIn(0,255)
                val v = (((112*r - 94*g - 18*b + 128) shr 8) + 128).coerceIn(0,255)
                val cx = x / 2
                val cy = y / 2
                uBuffer.put(uBase + cy * uPlane.rowStride + cx * uPlane.pixelStride, u.toByte())
                vBuffer.put(vBase + cy * vPlane.rowStride + cx * vPlane.pixelStride, v.toByte())
            }
        }
    }

    private fun rgbaToYuv420(src: ByteArray, dst: ByteArray, format: Int) {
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
                dst[yIndex++] = ((((66*r + 129*g + 25*b + 128) shr 8) + 16).coerceIn(0,255)).toByte()
                if (y % 2 == 0 && x % 2 == 0) {
                    val u = (((-38*r - 74*g + 112*b + 128) shr 8) + 128).coerceIn(0,255)
                    val v = (((112*r - 94*g - 18*b + 128) shr 8) + 128).coerceIn(0,255)
                    if (format == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) {
                        dst[uIndex++] = u.toByte()
                        dst[uIndex++] = v.toByte()
                    } else {
                        dst[uIndex++] = u.toByte()
                        dst[vIndex++] = v.toByte()
                    }
                }
            }
        }
    }

    private fun drain(end: Boolean): Boolean {
        var idle = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!end) return false
                    if (++idle > 100) return false
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (muxerStarted) throw IllegalStateException("Encoderformat wurde mehrfach geändert")
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    muxerStarted = true
                }
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0 && muxerStarted &&
                        (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buffer, info)
                    }
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    codec.releaseOutputBuffer(index, false)
                    if (eos) return true
                }
            }
        }
    }

    @Synchronized
    fun finish(): String {
        if (!stopped) {
            stopped = true
            var eosQueued = false
            val deadline = System.currentTimeMillis() + 5_000L
            while (!eosQueued && System.currentTimeMillis() < deadline) {
                val inputIndex = codec.dequeueInputBuffer(10_000)
                if (inputIndex >= 0) {
                    codec.queueInputBuffer(inputIndex, 0, 0, frameIndex * 1_000_000L / frameRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    eosQueued = true
                } else {
                    drain(false)
                }
            }
            if (!eosQueued) throw IllegalStateException("Encoder konnte das Video-Ende nicht einreihen")
            if (!drain(true)) throw IllegalStateException("Encoder hat das MP4-Ende nicht abgeschlossen")
            try { codec.stop() } finally { codec.release() }
            if (!muxerStarted) {
                muxer.release()
                throw IllegalStateException("Es wurden keine Videoframes codiert")
            }
            try { muxer.stop() } finally { muxer.release() }
            descriptor?.close()
            if (Build.VERSION.SDK_INT >= 29 && outputUri != null) {
                val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                val updated = context.contentResolver.update(outputUri, values, null, null)
                if (updated <= 0) throw IllegalStateException("MP4-Datei konnte nicht freigegeben werden")
            }
            if (frameIndex < 2) throw IllegalStateException("Aufnahme enthält zu wenige Videoframes")
        }
        return outputUri?.toString() ?: outputFile?.absolutePath.orEmpty()
    }
}
