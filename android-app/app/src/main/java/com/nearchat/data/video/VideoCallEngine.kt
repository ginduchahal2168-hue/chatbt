package com.nearchat.data.video

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.nearchat.data.crypto.CryptoEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Hardware-surface offline H.264 video engine:
 * - Single CameraX `Preview` use case feeding `MediaCodec.createInputSurface()` (no dual-Preview rejection).
 * - Splits H.264 Annex-B codec-config (`FRAME_CSD`) cleanly into `csd-0` (SPS) and `csd-1` (PPS).
 * - Reports explicit milestones: `onServerListening`, `onVideoConnected`, `onDecoderInitialized`, `onFirstFrameRendered`.
 * - Falls back cleanly to voice-only on any camera, codec, or socket error.
 */
@Singleton
class VideoCallEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val crypto: CryptoEngine
) {
    companion object {
        const val VIDEO_TCP_PORT = 50101
        private const val WIDTH = 480
        private const val HEIGHT = 360
        private const val FRAME_CSD: Byte = 1
        private const val FRAME_KEY: Byte = 2
        private const val FRAME_DELTA: Byte = 3

        /**
         * Splits combined Annex-B H.264 codec-config bytes into `csd-0` (SPS) and `csd-1` (PPS).
         */
        fun splitAvcCsd(csdBytes: ByteArray): Pair<ByteArray, ByteArray?> {
            val starts = mutableListOf<Int>()
            var i = 0
            while (i <= csdBytes.size - 3) {
                if (csdBytes[i] == 0.toByte() && csdBytes[i + 1] == 0.toByte()) {
                    if (i + 3 < csdBytes.size && csdBytes[i + 2] == 0.toByte() && csdBytes[i + 3] == 1.toByte()) {
                        starts.add(i)
                        i += 4
                        continue
                    } else if (csdBytes[i + 2] == 1.toByte()) {
                        starts.add(i)
                        i += 3
                        continue
                    }
                }
                i++
            }

            if (starts.size < 2) {
                return csdBytes to null
            }

            var sps: ByteArray? = null
            var pps: ByteArray? = null
            for (idx in starts.indices) {
                val start = starts[idx]
                val end = if (idx + 1 < starts.size) starts[idx + 1] else csdBytes.size
                val headerOffset = if (start + 3 < csdBytes.size && csdBytes[start + 2] == 0.toByte()) 4 else 3
                if (start + headerOffset < end) {
                    val nalType = csdBytes[start + headerOffset].toInt() and 0x1F
                    val slice = csdBytes.copyOfRange(start, end)
                    when (nalType) {
                        7 -> if (sps == null) sps = slice
                        8 -> if (pps == null) pps = slice
                    }
                }
            }
            return (sps ?: csdBytes) to pps
        }
    }

    private var encoder: MediaCodec? = null
    private var encoderInputSurface: Surface? = null
    private var decoder: MediaCodec? = null
    private var serverSocket: ServerSocket? = null
    private var clientSocket: Socket? = null
    private var sendOut: DataOutputStream? = null
    private var networkJob: Job? = null
    private var encodeJob: Job? = null
    private var keyframeJob: Job? = null
    private var cameraProvider: ProcessCameraProvider? = null

    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var useFrontCamera = true
    @Volatile private var cameraEnabled = true
    @Volatile private var stopped = true

    fun startVideoSession(
        scope: CoroutineScope,
        lifecycleOwner: LifecycleOwner,
        callId: String,
        callAesKey: ByteArray,
        isHostServer: Boolean,
        remoteHostIp: String,
        remoteSurface: Surface,
        onServerListening: (() -> Unit)? = null,
        onVideoConnected: (() -> Unit)? = null,
        onDecoderInitialized: (() -> Unit)? = null,
        onFirstFrameRendered: (() -> Unit)? = null,
        onFallbackAudioOnly: (String) -> Unit
    ) {
        stop()
        stopped = false
        val keyCopy = callAesKey.copyOf()

        val enc = try {
            setupSurfaceEncoder()
        } catch (e: Exception) {
            onFallbackAudioOnly("H.264 encoder unavailable (${e.message}); continuing voice only")
            return
        }
        encoder = enc

        networkJob = scope.launch(Dispatchers.IO) {
            var authenticatedVideoReceived = false
            try {
                val sock = if (isHostServer) {
                    val ss = ServerSocket(VIDEO_TCP_PORT).also {
                        it.reuseAddress = true
                        it.soTimeout = 10_000
                        serverSocket = it
                    }
                    onServerListening?.invoke()
                    ss.accept()
                } else {
                    connectWithRetry(remoteHostIp, VIDEO_TCP_PORT)
                }

                if (stopped || !isActive) {
                    runCatching { sock.close() }
                    return@launch
                }

                sock.soTimeout = 10_000
                clientSocket = sock
                val dos = DataOutputStream(sock.getOutputStream()).also { sendOut = it }
                val input = DataInputStream(sock.getInputStream())

                launchEncoderDrainLoop(scope, enc, dos, callId, keyCopy, onFallbackAudioOnly)

                val bufInfo = MediaCodec.BufferInfo()
                while (isActive && !stopped) {
                    val frameType = input.readByte()
                    val seq = input.readInt()
                    val ptsUs = input.readLong()
                    val encLen = input.readInt()
                    if (encLen <= 0 || encLen > 1_500_000) break
                    val encrypted = ByteArray(encLen)
                    input.readFully(encrypted)

                    val aad = "VIDEO|$callId|$frameType|$seq|$ptsUs".toByteArray(Charsets.UTF_8)
                    val nal = runCatching { crypto.decryptBytes(keyCopy, encrypted, aad) }.getOrNull()
                        ?: continue

                    if (!authenticatedVideoReceived) {
                        authenticatedVideoReceived = true
                        onVideoConnected?.invoke()
                    }
                    if (frameType == FRAME_CSD) {
                        if (decoder == null) {
                            val codec = configureAndStartDecoder(remoteSurface, nal)
                            decoder = codec
                            var firstFrameReported = false
                            codec.setOnFrameRenderedListener({ renderedCodec, _, _ ->
                                if (!stopped && decoder === renderedCodec && !firstFrameReported) {
                                    firstFrameReported = true
                                    onFirstFrameRendered?.invoke()
                                }
                            }, Handler(Looper.getMainLooper()))
                            onDecoderInitialized?.invoke()
                        }
                        continue
                    }

                    val dec = decoder ?: continue
                    val inIdx = dec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = dec.getInputBuffer(inIdx)
                        inBuf?.clear()
                        inBuf?.put(nal)
                        val flags = if (frameType == FRAME_KEY) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        dec.queueInputBuffer(inIdx, 0, nal.size, ptsUs, flags)
                    }
                    var outIdx = dec.dequeueOutputBuffer(bufInfo, 0)
                    while (outIdx >= 0) {
                        dec.releaseOutputBuffer(outIdx, true)
                        outIdx = dec.dequeueOutputBuffer(bufInfo, 0)
                    }
                }
            } catch (e: Exception) {
                if (!stopped && isActive) {
                    onFallbackAudioOnly("Video link ended (${e.message}); continuing voice call")
                    stop()
                }
            }
        }

        bindSinglePreviewToEncoder(lifecycleOwner, onFallbackAudioOnly)
    }

    private suspend fun connectWithRetry(host: String, port: Int): Socket {
        var lastError: Exception? = null
        repeat(4) { attempt ->
            try {
                return Socket().apply {
                    connect(InetSocketAddress(host, port), 3_000)
                }
            } catch (e: Exception) {
                lastError = e
                if (attempt < 3) delay(500L)
            }
        }
        throw lastError ?: IllegalStateException("Unable to connect video TCP socket to $host:$port")
    }

    private fun setupSurfaceEncoder(): MediaCodec {
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 420_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 15)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        return MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoderInputSurface = createInputSurface()
            start()
        }
    }

    private fun configureAndStartDecoder(surface: Surface, csdBytes: ByteArray): MediaCodec {
        val (sps, pps) = splitAvcCsd(csdBytes)
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(sps))
            if (pps != null) {
                setByteBuffer("csd-1", ByteBuffer.wrap(pps))
            }
        }
        return MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            configure(fmt, surface, null, 0)
            start()
        }
    }

    private fun launchEncoderDrainLoop(
        scope: CoroutineScope,
        enc: MediaCodec,
        dos: DataOutputStream,
        callId: String,
        aesKey: ByteArray,
        onError: (String) -> Unit
    ) {
        encodeJob?.cancel()
        keyframeJob?.cancel()

        keyframeJob = scope.launch(Dispatchers.IO) {
            while (isActive && !stopped) {
                delay(2_000L)
                try {
                    val params = Bundle().apply {
                        putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                    }
                    enc.setParameters(params)
                } catch (_: Exception) {
                }
            }
        }

        encodeJob = scope.launch(Dispatchers.IO) {
            val info = MediaCodec.BufferInfo()
            var seq = 0
            try {
                while (isActive && !stopped) {
                    val outIdx = enc.dequeueOutputBuffer(info, 15_000)
                    if (outIdx >= 0) {
                        val outBuf = enc.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0 && cameraEnabled) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val nal = ByteArray(info.size)
                            outBuf.get(nal)

                            val frameType = when {
                                (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0 -> FRAME_CSD
                                (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0 -> FRAME_KEY
                                else -> FRAME_DELTA
                            }
                            val currentSeq = seq++
                            val ptsUs = info.presentationTimeUs
                            val aad = "VIDEO|$callId|$frameType|$currentSeq|$ptsUs".toByteArray(Charsets.UTF_8)
                            val encrypted = crypto.encryptBytes(aesKey, nal, aad)

                            synchronized(dos) {
                                dos.writeByte(frameType.toInt())
                                dos.writeInt(currentSeq)
                                dos.writeLong(ptsUs)
                                dos.writeInt(encrypted.size)
                                dos.write(encrypted)
                                dos.flush()
                            }
                        }
                        enc.releaseOutputBuffer(outIdx, false)
                    }
                }
            } catch (e: Exception) {
                if (!stopped && isActive) {
                    onError("Video stream interrupted (${e.message}); continuing voice call")
                    stop()
                }
            }
        }
    }

    private fun bindSinglePreviewToEncoder(
        lifecycleOwner: LifecycleOwner,
        onError: (String) -> Unit
    ) {
        val encSurface = encoderInputSurface ?: run {
            onError("Camera encoder surface unavailable; continuing voice only")
            return
        }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (stopped) return@addListener
            try {
                val provider = future.get().also { cameraProvider = it }
                val encodePreview = Preview.Builder()
                    .setTargetResolution(Size(WIDTH, HEIGHT))
                    .build()
                encodePreview.setSurfaceProvider(cameraExecutor) { request ->
                    request.provideSurface(encSurface, cameraExecutor) { }
                }

                val selector = if (useFrontCamera) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }

                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, selector, encodePreview)
            } catch (e: Exception) {
                onError("Camera initialization failed (${e.message}); switched to voice-only")
                stop()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun switchCamera(lifecycleOwner: LifecycleOwner, onError: (String) -> Unit = {}) {
        useFrontCamera = !useFrontCamera
        bindSinglePreviewToEncoder(lifecycleOwner, onError)
    }

    fun setCameraEnabled(enabled: Boolean) {
        cameraEnabled = enabled
    }

    fun stop() {
        stopped = true
        keyframeJob?.cancel()
        encodeJob?.cancel()
        networkJob?.cancel()
        keyframeJob = null
        encodeJob = null
        networkJob = null
        runCatching { serverSocket?.close() }
        runCatching { clientSocket?.close() }
        serverSocket = null
        clientSocket = null
        sendOut = null
        ContextCompat.getMainExecutor(context).execute {
            runCatching { cameraProvider?.unbindAll() }
        }
        runCatching { encoder?.stop(); encoder?.release() }
        runCatching { encoderInputSurface?.release() }
        runCatching { decoder?.stop(); decoder?.release() }
        encoder = null
        encoderInputSurface = null
        decoder = null
    }
}
