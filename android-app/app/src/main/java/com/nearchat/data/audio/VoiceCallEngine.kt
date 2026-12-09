package com.nearchat.data.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import com.nearchat.data.crypto.CryptoEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.TreeMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

enum class VoiceTransportMode { NEARBY_BYTES, WIFI_DIRECT_UDP }

data class VoiceQualityStats(
    val modeLabel: String = "Nearby P2P (ADPCM 32 kbps)",
    val lossPercent: Int = 0,
    val jitterMs: Int = 0,
    val framesSent: Long = 0,
    val framesReceived: Long = 0
)

/**
 * Real-time encrypted offline voice engine:
 * - Bounded outgoing Channel (capacity = 5, DROP_OLDEST) decouples AudioRecord from slow BT/UDP IO.
 * - Adaptive jitter buffer (2–4 frames @ 40 ms) + blocking AudioTrack WRITE_BLOCKING pacing (no fixed delay drift).
 * - PLC attenuation applied only when an expected sequence frame is genuinely missing.
 * - Automatic fallback from Wi-Fi Direct UDP to Nearby Connections bytes if no UDP packet arrives for 3 seconds.
 * - Explicit lifecycle stage callbacks: transport ready, AudioRecord capture started, and first remote audio frame decoded.
 */
@Singleton
class VoiceCallEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val crypto: CryptoEngine
) {
    companion object {
        const val SAMPLE_RATE = 8000
        const val FRAME_SAMPLES = 320 // 40 ms @ 8 kHz
        const val PCM_BYTES = FRAME_SAMPLES * 2 // 640 bytes raw PCM
        const val HEADER_BYTES = 16 // 4B magic ("NCV1") + 4B seq + 8B timestampMs
        const val DEFAULT_AUDIO_UDP_PORT = 50100
        const val UDP_INACTIVITY_TIMEOUT_MS = 3_000L
        val MAGIC_VOICE_HEADER = byteArrayOf(0x4E, 0x43, 0x56, 0x31) // "NCV1"
    }

    private var socket: DatagramSocket? = null
    private var captureJob: Job? = null
    private var sendWriterJob: Job? = null
    private var playJob: Job? = null
    private var udpRecvJob: Job? = null
    private var udpWatchdogJob: Job? = null
    private var sendChannel: Channel<ByteArray>? = null

    @Volatile private var muted = false
    @Volatile private var activeCallId: String = ""
    @Volatile private var activeAesKey: ByteArray? = null
    @Volatile private var activeMode: VoiceTransportMode = VoiceTransportMode.NEARBY_BYTES
    @Volatile private var lastUdpRxAtMs: Long = 0L
    @Volatile private var firstRemoteAudioReported = false
    @Volatile private var firstAudioCallback: (() -> Unit)? = null

    private val jitterBuffer = TreeMap<Int, ByteArray>()
    private val jitterLock = Any()

    private val _quality = MutableStateFlow(VoiceQualityStats())
    val quality: StateFlow<VoiceQualityStats> = _quality.asStateFlow()

    @SuppressLint("MissingPermission")
    fun start(
        scope: CoroutineScope,
        callId: String,
        callAesKey: ByteArray,
        mode: VoiceTransportMode,
        remoteHostIp: String? = null,
        localPort: Int = DEFAULT_AUDIO_UDP_PORT,
        remotePort: Int = DEFAULT_AUDIO_UDP_PORT,
        onSendNearbyFrame: (suspend (ByteArray) -> Unit)? = null,
        onTransportReady: ((VoiceTransportMode) -> Unit)? = null,
        onCaptureStarted: (() -> Unit)? = null,
        onFirstRemoteAudio: (() -> Unit)? = null,
        onModeFallbackToNearby: ((String) -> Unit)? = null,
        onError: (String) -> Unit
    ) {
        stop()
        activeCallId = callId
        activeAesKey = callAesKey.copyOf()
        activeMode = mode
        firstRemoteAudioReported = false
        firstAudioCallback = onFirstRemoteAudio
        synchronized(jitterLock) { jitterBuffer.clear() }

        val udp: DatagramSocket? = if (mode == VoiceTransportMode.WIFI_DIRECT_UDP && !remoteHostIp.isNullOrBlank()) {
            try {
                DatagramSocket(localPort).apply { reuseAddress = true }
            } catch (e: Exception) {
                activeMode = VoiceTransportMode.NEARBY_BYTES
                onModeFallbackToNearby?.invoke("UDP bind failed (${e.message}); using Nearby P2P voice")
                null
            }
        } else {
            activeMode = VoiceTransportMode.NEARBY_BYTES
            null
        }
        socket = udp
        lastUdpRxAtMs = System.currentTimeMillis()
        onTransportReady?.invoke(activeMode)

        val initialLabel = if (activeMode == VoiceTransportMode.WIFI_DIRECT_UDP) {
            "Wi-Fi Direct / LAN UDP (ADPCM E2EE)"
        } else {
            "Nearby P2P (ADPCM 32 kbps E2EE)"
        }
        _quality.value = VoiceQualityStats(modeLabel = initialLabel)

        val channel = Channel<ByteArray>(capacity = 5, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        sendChannel = channel

        fun triggerFallback(reason: String) {
            if (activeMode == VoiceTransportMode.WIFI_DIRECT_UDP) {
                activeMode = VoiceTransportMode.NEARBY_BYTES
                runCatching { socket?.close() }
                socket = null
                udpRecvJob?.cancel()
                udpWatchdogJob?.cancel()
                _quality.value = _quality.value.copy(modeLabel = "Nearby P2P (Auto-fallback)")
                onModeFallbackToNearby?.invoke(reason)
            }
        }

        // Separate network writer coroutine so slow Bluetooth/UDP IO never blocks AudioRecord
        sendWriterJob = scope.launch(Dispatchers.IO) {
            val remoteAddr = if (!remoteHostIp.isNullOrBlank()) {
                runCatching { InetAddress.getByName(remoteHostIp) }.getOrNull()
            } else null

            for (packetBytes in channel) {
                if (!isActive) break
                if (activeMode == VoiceTransportMode.WIFI_DIRECT_UDP && socket != null && remoteAddr != null) {
                    try {
                        socket?.send(DatagramPacket(packetBytes, packetBytes.size, remoteAddr, remotePort))
                    } catch (e: Exception) {
                        triggerFallback("UDP send failed (${e.message}); switched to Nearby P2P voice")
                        runCatching { onSendNearbyFrame?.invoke(packetBytes) }
                    }
                } else {
                    runCatching { onSendNearbyFrame?.invoke(packetBytes) }
                }
                _quality.value = _quality.value.copy(framesSent = _quality.value.framesSent + 1)
            }
        }

        // AudioRecord capture coroutine (40 ms frames -> IMA-ADPCM -> AES-256-GCM -> Channel.trySend)
        captureJob = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, PCM_BYTES * 4)
                )
            } catch (se: SecurityException) {
                onError("Microphone permission missing (${se.message})")
                return@launch
            }
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                onError("Microphone initialization failed (check RECORD_AUDIO permission)")
                return@launch
            }
            val aec = if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
            } else null
            val ns = if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
            } else null

            val pcmBuf = ByteArray(PCM_BYTES)
            var seq = 0
            try {
                recorder.startRecording()
                onCaptureStarted?.invoke()
                while (isActive) {
                    val read = recorder.read(pcmBuf, 0, pcmBuf.size)
                    if (read == PCM_BYTES) {
                        if (muted) pcmBuf.fill(0)
                        val adpcm = ImaAdpcmCodec.encode(pcmBuf, read)
                        val ts = System.currentTimeMillis()
                        val currentSeq = seq++
                        val aad = "VOICE|$callId|$currentSeq|$ts".toByteArray(Charsets.UTF_8)
                        val encrypted = crypto.encryptBytes(callAesKey, adpcm, aad)

                        val packetBytes = ByteBuffer.allocate(HEADER_BYTES + encrypted.size).apply {
                            put(MAGIC_VOICE_HEADER)
                            putInt(currentSeq)
                            putLong(ts)
                            put(encrypted)
                        }.array()

                        channel.trySend(packetBytes)
                    }
                }
            } catch (e: Exception) {
                if (isActive) onError("Voice capture stopped: ${e.message}")
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
                aec?.release()
                ns?.release()
            }
        }

        if (udp != null && activeMode == VoiceTransportMode.WIFI_DIRECT_UDP) {
            udpRecvJob = scope.launch(Dispatchers.IO) {
                val recvBuf = ByteArray(HEADER_BYTES + 512)
                val packet = DatagramPacket(recvBuf, recvBuf.size)
                try {
                    while (isActive && activeMode == VoiceTransportMode.WIFI_DIRECT_UDP) {
                        udp.receive(packet)
                        if (packet.length > HEADER_BYTES) {
                            lastUdpRxAtMs = System.currentTimeMillis()
                            onIncomingVoicePacket(recvBuf.copyOfRange(0, packet.length))
                        }
                    }
                } catch (_: Exception) {
                    // Clean exit on hangup or fallback
                }
            }

            // Watchdog: switch to Nearby bytes automatically if no UDP packet arrives within 3 seconds
            udpWatchdogJob = scope.launch(Dispatchers.IO) {
                while (isActive && activeMode == VoiceTransportMode.WIFI_DIRECT_UDP) {
                    delay(500L)
                    if (System.currentTimeMillis() - lastUdpRxAtMs >= UDP_INACTIVITY_TIMEOUT_MS) {
                        triggerFallback("No UDP voice packet for 3s — switched to Nearby P2P voice")
                        break
                    }
                }
            }
        }

        // Blocking AudioTrack playback paced by audio hardware clock (320 samples = 40 ms @ 8 kHz)
        playJob = scope.launch(Dispatchers.IO) {
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(minBuf, PCM_BYTES * 4))
                .build()

            var nextPlaySeq = -1
            var lastGoodPcm = ByteArray(PCM_BYTES)
            var bufferedReady = false
            var totalExpected = 0L
            var lostCount = 0L

            try {
                track.play()
                while (isActive) {
                    val currentJitter = _quality.value.jitterMs
                    val adaptiveTarget = when {
                        currentJitter > 80 -> 4
                        currentJitter > 35 -> 3
                        else -> 2
                    }

                    var frameToPlay: ByteArray? = null
                    var waitingForInitialBuffer = false

                    synchronized(jitterLock) {
                        while (bufferedReady && jitterBuffer.isNotEmpty() && jitterBuffer.firstKey() < nextPlaySeq) {
                            jitterBuffer.remove(jitterBuffer.firstKey())
                        }

                        if (!bufferedReady) {
                            if (jitterBuffer.size >= adaptiveTarget) {
                                bufferedReady = true
                                nextPlaySeq = jitterBuffer.firstKey()
                            } else {
                                waitingForInitialBuffer = true
                            }
                        }

                        if (bufferedReady) {
                            val exact = jitterBuffer.remove(nextPlaySeq)
                            if (exact != null) {
                                frameToPlay = exact
                                nextPlaySeq++
                                totalExpected++
                            } else if (jitterBuffer.isNotEmpty() && jitterBuffer.firstKey() > nextPlaySeq) {
                                lostCount++
                                totalExpected++
                                frameToPlay = applyPlcAttenuation(lastGoodPcm)
                                nextPlaySeq++
                            } else if (totalExpected > 0L) {
                                lostCount++
                                totalExpected++
                                frameToPlay = applyPlcAttenuation(lastGoodPcm)
                                nextPlaySeq++
                            } else {
                                waitingForInitialBuffer = true
                            }
                        }
                    }

                    if (waitingForInitialBuffer || frameToPlay == null) {
                        delay(20L)
                        continue
                    }

                    lastGoodPcm = frameToPlay!!
                    track.write(frameToPlay!!, 0, frameToPlay!!.size, AudioTrack.WRITE_BLOCKING)
                    val lossPct = if (totalExpected > 0) {
                        ((lostCount * 100L) / totalExpected).toInt().coerceIn(0, 100)
                    } else 0
                    _quality.value = _quality.value.copy(lossPercent = lossPct)
                }
            } catch (_: Exception) {
                // Clean stop
            } finally {
                runCatching { track.stop() }
                track.release()
            }
        }
    }

    fun onIncomingVoicePacket(bytes: ByteArray) {
        if (bytes.size <= HEADER_BYTES) return
        for (i in 0 until 4) {
            if (bytes[i] != MAGIC_VOICE_HEADER[i]) return
        }
        val aesKey = activeAesKey ?: return
        val callId = activeCallId
        val bb = ByteBuffer.wrap(bytes)
        bb.position(4)
        val seq = bb.int
        val ts = bb.long
        val encrypted = ByteArray(bytes.size - HEADER_BYTES)
        bb.get(encrypted)

        val aad = "VOICE|$callId|$seq|$ts".toByteArray(Charsets.UTF_8)
        val adpcm = runCatching { crypto.decryptBytes(aesKey, encrypted, aad) }.getOrNull() ?: return
        val pcm = ImaAdpcmCodec.decode(adpcm, FRAME_SAMPLES)
        if (pcm.isEmpty()) return

        if (!firstRemoteAudioReported) {
            firstRemoteAudioReported = true
            firstAudioCallback?.invoke()
        }

        val transitDelta = abs(System.currentTimeMillis() - ts).toInt().coerceIn(0, 2000)
        synchronized(jitterLock) {
            jitterBuffer[seq] = pcm
            while (jitterBuffer.size > 20) {
                jitterBuffer.remove(jitterBuffer.firstKey())
            }
        }
        val prevJitter = _quality.value.jitterMs
        val smoothedJitter = (prevJitter * 3 + transitDelta) / 4
        _quality.value = _quality.value.copy(
            framesReceived = _quality.value.framesReceived + 1,
            jitterMs = smoothedJitter
        )
    }

    private fun applyPlcAttenuation(prevPcm: ByteArray): ByteArray {
        val out = ByteArray(prevPcm.size)
        var i = 0
        while (i + 1 < prevPcm.size) {
            val s = ((prevPcm[i + 1].toInt() shl 8) or (prevPcm[i].toInt() and 0xFF)).toShort().toInt()
            val decayed = (s * 7) / 10
            out[i] = (decayed and 0xFF).toByte()
            out[i + 1] = ((decayed shr 8) and 0xFF).toByte()
            i += 2
        }
        return out
    }

    fun setMuted(isMuted: Boolean) {
        muted = isMuted
    }

    fun configureAudioRouting(speakerOn: Boolean, preferBluetooth: Boolean = false) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val targetType = when {
                preferBluetooth -> AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                speakerOn -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                else -> AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            }
            val device = am.availableCommunicationDevices.firstOrNull { it.type == targetType }
            if (device != null) {
                am.setCommunicationDevice(device)
                return
            }
        }
        @Suppress("DEPRECATION")
        am.isSpeakerphoneOn = speakerOn
    }

    fun resetAudioRouting() {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.clearCommunicationDevice()
        }
        @Suppress("DEPRECATION")
        am.isSpeakerphoneOn = false
        am.mode = AudioManager.MODE_NORMAL
    }

    fun stop() {
        captureJob?.cancel()
        sendWriterJob?.cancel()
        playJob?.cancel()
        udpRecvJob?.cancel()
        udpWatchdogJob?.cancel()
        captureJob = null
        sendWriterJob = null
        playJob = null
        udpRecvJob = null
        udpWatchdogJob = null
        sendChannel?.close()
        sendChannel = null
        activeAesKey = null
        activeCallId = ""
        firstRemoteAudioReported = false
        firstAudioCallback = null
        synchronized(jitterLock) { jitterBuffer.clear() }
        runCatching { socket?.close() }
        socket = null
        resetAudioRouting()
    }
}
