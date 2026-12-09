package com.nearchat.call

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.Ringtone
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nearchat.MainActivity
import com.nearchat.NearChatApp
import com.nearchat.data.audio.VoiceCallEngine
import com.nearchat.data.audio.VoiceQualityStats
import com.nearchat.data.audio.VoiceTransportMode
import com.nearchat.data.db.CallLogEntity
import com.nearchat.data.repository.ChatRepository
import com.nearchat.data.repository.IncomingCallSignal
import com.nearchat.data.video.VideoCallEngine
import com.nearchat.data.wifidirect.WifiDirectFallbackTransport
import com.nearchat.service.NearChatForegroundService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class CallStatus {
    IDLE,
    RINGING,
    CONNECTING,
    MEDIA_NEGOTIATING,
    AUDIO_CONNECTED,
    VIDEO_CONNECTED,
    ACTIVE,
    FAILED,
    DISCONNECTED
}

enum class CallDirection {
    OUTGOING,
    INCOMING
}

data class CallMediaStages(
    val signalingConnected: Boolean = false,
    val voiceTransportConnected: Boolean = false,
    val audioCaptureInitialized: Boolean = false,
    val remoteAudioReceived: Boolean = false,
    val videoTcpConnected: Boolean = false,
    val videoDecoderInitialized: Boolean = false,
    val firstVideoFrameRendered: Boolean = false
)

object CallStateMachine {
    private val validTransitions: Map<CallStatus, Set<CallStatus>> = mapOf(
        CallStatus.IDLE to setOf(CallStatus.RINGING),
        CallStatus.RINGING to setOf(CallStatus.CONNECTING, CallStatus.FAILED, CallStatus.DISCONNECTED),
        CallStatus.CONNECTING to setOf(CallStatus.MEDIA_NEGOTIATING, CallStatus.FAILED, CallStatus.DISCONNECTED),
        CallStatus.MEDIA_NEGOTIATING to setOf(CallStatus.AUDIO_CONNECTED, CallStatus.FAILED, CallStatus.DISCONNECTED),
        CallStatus.AUDIO_CONNECTED to setOf(CallStatus.VIDEO_CONNECTED, CallStatus.ACTIVE, CallStatus.FAILED, CallStatus.DISCONNECTED),
        CallStatus.VIDEO_CONNECTED to setOf(CallStatus.ACTIVE, CallStatus.AUDIO_CONNECTED, CallStatus.FAILED, CallStatus.DISCONNECTED),
        CallStatus.ACTIVE to setOf(CallStatus.AUDIO_CONNECTED, CallStatus.VIDEO_CONNECTED, CallStatus.FAILED, CallStatus.DISCONNECTED),
        CallStatus.FAILED to setOf(CallStatus.DISCONNECTED, CallStatus.IDLE),
        CallStatus.DISCONNECTED to setOf(CallStatus.IDLE, CallStatus.RINGING)
    )

    fun isValidTransition(from: CallStatus, to: CallStatus): Boolean {
        if (from == to) return true
        return validTransitions[from]?.contains(to) == true
    }

    /**
     * Computes the exact ordered progression path for the given media stages.
     * - Never emits ACTIVE before authenticated remote audio is received.
     * - For video calls, never emits VIDEO_CONNECTED or ACTIVE before first remote video frame is rendered.
     */
    fun computeMediaProgression(
        currentStatus: CallStatus,
        isVideo: Boolean,
        stages: CallMediaStages
    ): List<CallStatus> {
        if (currentStatus == CallStatus.IDLE ||
            currentStatus == CallStatus.RINGING ||
            currentStatus == CallStatus.FAILED ||
            currentStatus == CallStatus.DISCONNECTED
        ) {
            return listOf(currentStatus)
        }

        val audioReady = stages.voiceTransportConnected &&
            stages.audioCaptureInitialized &&
            stages.remoteAudioReceived
        val videoReady = isVideo &&
            stages.videoTcpConnected &&
            stages.videoDecoderInitialized &&
            stages.firstVideoFrameRendered

        if (!stages.signalingConnected) {
            return listOf(CallStatus.CONNECTING)
        }
        if (!audioReady) {
            return listOf(CallStatus.MEDIA_NEGOTIATING)
        }

        if (!isVideo) {
            val steps = mutableListOf<CallStatus>()
            if (currentStatus == CallStatus.CONNECTING || currentStatus == CallStatus.MEDIA_NEGOTIATING) {
                steps.add(CallStatus.AUDIO_CONNECTED)
            }
            steps.add(CallStatus.ACTIVE)
            return steps
        }

        if (!videoReady) {
            return listOf(CallStatus.AUDIO_CONNECTED)
        }

        val steps = mutableListOf<CallStatus>()
        if (currentStatus == CallStatus.CONNECTING || currentStatus == CallStatus.MEDIA_NEGOTIATING) {
            steps.add(CallStatus.AUDIO_CONNECTED)
        }
        if (currentStatus != CallStatus.VIDEO_CONNECTED && currentStatus != CallStatus.ACTIVE) {
            steps.add(CallStatus.VIDEO_CONNECTED)
        }
        steps.add(CallStatus.ACTIVE)
        return steps
    }
}

data class CallUiState(
    val callId: String = "",
    val peerId: String = "",
    val peerName: String = "",
    val isVideo: Boolean = false,
    val direction: CallDirection = CallDirection.OUTGOING,
    val status: CallStatus = CallStatus.IDLE,
    val statusHistory: List<CallStatus> = listOf(CallStatus.IDLE),
    val stages: CallMediaStages = CallMediaStages(),
    val startedAtMs: Long = 0L,
    val connectedAtMs: Long = 0L,
    val micMuted: Boolean = false,
    val speakerOn: Boolean = false,
    val cameraOn: Boolean = true,
    val remoteIp: String? = null,
    val remoteIsP2p: Boolean = false,
    val remoteGroupFormed: Boolean = false,
    val remoteGroupOwnerIp: String? = null,
    val isHostServer: Boolean = false,
    val videoServerReady: Boolean = false,
    val transportMode: VoiceTransportMode = VoiceTransportMode.NEARBY_BYTES,
    val callAesKey: ByteArray? = null,
    val failureReason: String? = null,
    val statusNote: String = ""
) {
    val isVoiceFlowing: Boolean
        get() = stages.voiceTransportConnected && stages.audioCaptureInitialized && stages.remoteAudioReceived

    val isVideoFlowing: Boolean
        get() = isVideo && stages.videoTcpConnected && stages.videoDecoderInitialized && stages.firstVideoFrameRendered
}

@Singleton
class CallManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: ChatRepository,
    private val voiceEngine: VoiceCallEngine,
    private val videoEngine: VideoCallEngine,
    private val wifiDirect: WifiDirectFallbackTransport
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(CallUiState())
    val state: StateFlow<CallUiState> = _state.asStateFlow()

    val voiceQuality: StateFlow<VoiceQualityStats> = voiceEngine.quality

    private var ringtone: Ringtone? = null
    private var ringTimeoutJob: Job? = null
    private var autoResetJob: Job? = null

    init {
        scope.launch {
            repository.callSignals.collect { sig ->
                handleSignal(sig)
            }
        }
        scope.launch {
            repository.incomingVoiceFrames.collect { bytes ->
                val curStatus = _state.value.status
                if (curStatus == CallStatus.CONNECTING ||
                    curStatus == CallStatus.MEDIA_NEGOTIATING ||
                    curStatus == CallStatus.AUDIO_CONNECTED ||
                    curStatus == CallStatus.VIDEO_CONNECTED ||
                    curStatus == CallStatus.ACTIVE
                ) {
                    voiceEngine.onIncomingVoicePacket(bytes)
                }
            }
        }
    }

    suspend fun startOutgoingCall(peerId: String, peerName: String, isVideo: Boolean): String? {
        if (_state.value.status == CallStatus.DISCONNECTED || _state.value.status == CallStatus.FAILED) {
            autoResetJob?.cancel()
            _state.value = CallUiState()
        }
        if (_state.value.status != CallStatus.IDLE) return "Already in a call"
        if (!hasAudioPermission()) return "Microphone permission is required for calls"
        if (isVideo && !hasCameraPermission()) return "Camera permission is required for video calls"

        val localDeviceId = repository.getLocalDeviceId()
        if (localDeviceId.isBlank()) return "Local device profile not initialized"

        val callId = UUID.randomUUID().toString()
        val aesKey = repository.derivePeerCallSessionKey(peerId, callId)
            ?: return "Encryption key with $peerName not ready yet. Reconnect first."

        var effectiveVideo = isVideo
        var videoFallbackNote = ""
        if (effectiveVideo && !wifiDirect.state.value.groupFormed) {
            repository.sendCallSignal(
                peerId,
                JSONObject().put("action", "WFD_PREPARE").put("callId", callId).toString()
            )
            delay(400L)
            val peerMac = WifiDirectFallbackTransport.normalizeValidMac(repository.getPeerWifiP2pMac(peerId))
            val p2pResult = wifiDirect.establishP2pConnection(
                targetDeviceId = peerId,
                targetMac = peerMac,
                targetDisplayName = peerName,
                groupOwnerIntent = 15,
                timeoutMs = 16_000L
            )
            if (!p2pResult.success && !wifiDirect.hasFastIpLink()) {
                effectiveVideo = false
                videoFallbackNote = "Wi-Fi Direct video unavailable (${p2pResult.message}); starting voice-only call"
                repository.reportServiceError(videoFallbackNote)
            }
        }

        wifiDirect.refreshLocalIp()
        val wfd = wifiDirect.state.value
        val localIp = wfd.localP2pIp ?: wfd.localWlanIp
        val localIsP2p = wfd.groupFormed && !wfd.localP2pIp.isNullOrBlank()
        if (effectiveVideo && localIp.isNullOrBlank()) {
            effectiveVideo = false
            videoFallbackNote = "No Wi-Fi Direct / LAN IP available for video; starting voice-only call"
            repository.reportServiceError(videoFallbackNote)
        }

        if (!localIp.isNullOrBlank()) {
            wifiDirect.startReachabilityProbeResponder(
                callId = callId,
                localDeviceId = localDeviceId,
                expectedPeerId = peerId,
                callAesKey = aesKey,
                durationMs = 25_000L
            )
        }

        val offer = JSONObject().apply {
            put("action", "CALL_OFFER")
            put("callId", callId)
            put("isVideo", effectiveVideo)
            if (!localIp.isNullOrBlank()) put("hostIp", localIp)
            put("isP2p", localIsP2p)
            put("groupFormed", wfd.groupFormed)
            if (!wfd.groupOwnerIp.isNullOrBlank()) put("groupOwnerIp", wfd.groupOwnerIp)
            wfd.thisDeviceAddress?.let { WifiDirectFallbackTransport.normalizeValidMac(it) }?.let {
                put("wifiP2pMac", it)
            }
            put("audioPort", VoiceCallEngine.DEFAULT_AUDIO_UDP_PORT)
        }.toString()

        val sent = repository.sendCallSignal(peerId, offer)
        if (!sent) {
            wifiDirect.stopReachabilityProbeResponder()
            return "Peer is not connected over Nearby link"
        }

        if (!elevateForegroundService(effectiveVideo)) {
            wifiDirect.stopReachabilityProbeResponder()
            return "Cannot start call: foreground service blocked by OS restrictions."
        }

        _state.value = CallUiState(
            callId = callId,
            peerId = peerId,
            peerName = peerName,
            isVideo = effectiveVideo,
            direction = CallDirection.OUTGOING,
            status = CallStatus.RINGING,
            statusHistory = listOf(CallStatus.IDLE, CallStatus.RINGING),
            startedAtMs = System.currentTimeMillis(),
            speakerOn = effectiveVideo,
            cameraOn = effectiveVideo,
            isHostServer = true,
            callAesKey = aesKey,
            statusNote = videoFallbackNote.ifBlank {
                if (localIsP2p) "Ringing (Wi-Fi Direct Group Ready)…" else "Ringing over Nearby P2P…"
            }
        )
        startRingTimeout(callId)
        return null
    }

    fun acceptIncomingCall() {
        val current = _state.value
        if (current.status != CallStatus.RINGING || current.direction != CallDirection.INCOMING) return
        stopRingtoneAndNotification()

        if (!hasAudioPermission()) {
            rejectIncomingCallWithReason("Microphone permission denied")
            return
        }
        if (current.isVideo && !hasCameraPermission()) {
            rejectIncomingCallWithReason("Camera permission denied")
            return
        }
        if (!elevateForegroundService(current.isVideo)) {
            rejectIncomingCallWithReason("Foreground call service blocked by Android")
            return
        }

        transitionTo(CallStatus.CONNECTING, "Accepting call · Negotiating encrypted transport…")

        scope.launch {
            val localDeviceId = repository.getLocalDeviceId()
            val aesKey = current.callAesKey ?: repository.derivePeerCallSessionKey(current.peerId, current.callId)
            if (aesKey == null || localDeviceId.isBlank()) {
                failCall("Missing E2EE session key for ${current.peerName}")
                return@launch
            }

            wifiDirect.refreshLocalIp()
            val wfd = wifiDirect.state.value
            val localIp = wfd.localP2pIp ?: wfd.localWlanIp
            val localIsP2p = wfd.groupFormed && !wfd.localP2pIp.isNullOrBlank()
            val remoteIp = current.remoteIp

            if (!localIp.isNullOrBlank()) {
                wifiDirect.startReachabilityProbeResponder(
                    callId = current.callId,
                    localDeviceId = localDeviceId,
                    expectedPeerId = current.peerId,
                    callAesKey = aesKey,
                    durationMs = 20_000L
                )
            }

            val useUdp = isSafeReachableIpPair(
                callId = current.callId,
                localDeviceId = localDeviceId,
                peerId = current.peerId,
                callAesKey = aesKey,
                localIp = localIp,
                remoteIp = remoteIp,
                localIsP2p = localIsP2p,
                remoteIsP2p = current.remoteIsP2p,
                localGroupFormed = wfd.groupFormed,
                localGroupOwnerIp = wfd.groupOwnerIp,
                remoteGroupFormed = current.remoteGroupFormed,
                remoteGroupOwnerIp = current.remoteGroupOwnerIp
            )

            var activeVideo = current.isVideo
            var fallbackMsg: String? = null
            if (activeVideo && !useUdp) {
                activeVideo = false
                fallbackMsg = "Video disabled: authenticated TCP handshake over Wi-Fi Direct failed; continuing voice only."
                repository.reportServiceError(fallbackMsg)
            }

            val acceptJson = JSONObject().apply {
                put("action", "CALL_ACCEPT")
                put("callId", current.callId)
                if (!localIp.isNullOrBlank()) put("hostIp", localIp)
                put("isP2p", localIsP2p)
                put("groupFormed", wfd.groupFormed)
                if (!wfd.groupOwnerIp.isNullOrBlank()) put("groupOwnerIp", wfd.groupOwnerIp)
                put("transportMode", if (useUdp) "UDP" else "NEARBY")
                put("videoAccepted", activeVideo)
            }.toString()
            val sent = repository.sendCallSignal(current.peerId, acceptJson)
            if (!sent) {
                failCall("Unable to deliver CALL_ACCEPT signal over Nearby link")
                return@launch
            }

            beginAudioMedia(
                callId = current.callId,
                peerId = current.peerId,
                aesKey = aesKey,
                remoteIp = if (useUdp) remoteIp else null,
                mode = if (useUdp) VoiceTransportMode.WIFI_DIRECT_UDP else VoiceTransportMode.NEARBY_BYTES,
                isVideo = activeVideo,
                overrideStatusNote = fallbackMsg
            )
        }
    }

    /**
     * Validates direct IP eligibility without any reliance on ICMP ping or raw subnet heuristics:
     * 1. Requires valid non-blank `p2p*`/`wlan*` IPv4 addresses on both sides.
     * 2. Requires EITHER both devices confirmed in the SAME Wi-Fi Direct group OR matching `/24` LAN candidate.
     * 3. ALWAYS verifies peer identity & reachability with an authenticated AES-256-GCM TCP handshake on port 50102.
     */
    private suspend fun isSafeReachableIpPair(
        callId: String,
        localDeviceId: String,
        peerId: String,
        callAesKey: ByteArray,
        localIp: String?,
        remoteIp: String?,
        localIsP2p: Boolean,
        remoteIsP2p: Boolean,
        localGroupFormed: Boolean,
        localGroupOwnerIp: String?,
        remoteGroupFormed: Boolean,
        remoteGroupOwnerIp: String?
    ): Boolean {
        if (localIp.isNullOrBlank() || remoteIp.isNullOrBlank()) return false
        val sameP2pGroup = WifiDirectFallbackTransport.isSameWifiDirectGroup(
            localGroupFormed = localGroupFormed,
            localGroupOwnerIp = localGroupOwnerIp,
            remoteGroupFormed = remoteGroupFormed,
            remoteGroupOwnerIp = remoteGroupOwnerIp
        )
        val bothP2pSameGroup = localIsP2p && remoteIsP2p && sameP2pGroup
        val sameLanSubnet = WifiDirectFallbackTransport.isSameSlash24Subnet(localIp, remoteIp)
        if (!bothP2pSameGroup && !sameLanSubnet) {
            return false
        }
        return wifiDirect.testTcpReachability(
            remoteIp = remoteIp,
            callId = callId,
            localDeviceId = localDeviceId,
            expectedPeerId = peerId,
            callAesKey = callAesKey,
            timeoutMs = 2_500,
            maxAttempts = 2
        )
    }

    fun rejectIncomingCall() = rejectIncomingCallWithReason(null)

    private fun rejectIncomingCallWithReason(reason: String?) {
        val current = _state.value
        if (current.status != CallStatus.RINGING || current.direction != CallDirection.INCOMING) return
        stopRingtoneAndNotification()
        wifiDirect.stopReachabilityProbeResponder()
        scope.launch {
            val rej = JSONObject().apply {
                put("action", "CALL_REJECT")
                put("callId", current.callId)
                if (!reason.isNullOrBlank()) put("reason", reason)
            }.toString()
            repository.sendCallSignal(current.peerId, rej)
            persistCallLog(current, "rejected")
            disconnectAndReset(reason ?: "Call declined")
        }
    }

    fun failCall(reason: String) {
        val current = _state.value
        if (current.status == CallStatus.IDLE) return
        ringTimeoutJob?.cancel()
        stopRingtoneAndNotification()
        wifiDirect.stopReachabilityProbeResponder()
        voiceEngine.stop()
        videoEngine.stop()
        demoteForegroundService()

        val cur = _state.value
        val nextHistory = if (CallStateMachine.isValidTransition(cur.status, CallStatus.FAILED)) {
            appendHistory(cur.statusHistory, CallStatus.FAILED)
        } else {
            cur.statusHistory
        }
        _state.value = cur.copy(
            status = CallStatus.FAILED,
            statusHistory = nextHistory,
            failureReason = reason,
            statusNote = reason
        )
        repository.reportServiceError(reason)

        scope.launch {
            if (current.peerId.isNotBlank() && current.callId.isNotBlank()) {
                val endJson = JSONObject().apply {
                    put("action", "CALL_END")
                    put("callId", current.callId)
                    put("reason", reason)
                }.toString()
                repository.sendCallSignal(current.peerId, endJson)
            }
            persistCallLog(current, "failed")
        }
    }

    fun dismissEndedCall() {
        val cur = _state.value
        if (cur.status == CallStatus.IDLE) return
        autoResetJob?.cancel()
        if (cur.status == CallStatus.FAILED || cur.status == CallStatus.DISCONNECTED) {
            _state.value = CallUiState()
        } else {
            endCall()
        }
    }

    fun endCall() {
        val current = _state.value
        if (current.status == CallStatus.IDLE) return
        if (current.status == CallStatus.FAILED || current.status == CallStatus.DISCONNECTED) {
            dismissEndedCall()
            return
        }
        ringTimeoutJob?.cancel()
        stopRingtoneAndNotification()
        wifiDirect.stopReachabilityProbeResponder()
        voiceEngine.stop()
        videoEngine.stop()
        demoteForegroundService()
        scope.launch {
            val endJson = JSONObject().apply {
                put("action", "CALL_END")
                put("callId", current.callId)
            }.toString()
            repository.sendCallSignal(current.peerId, endJson)
            val outcome = if (current.connectedAtMs > 0L) "answered" else "missed"
            persistCallLog(current, outcome)
            disconnectAndReset("Call ended")
        }
    }

    private fun disconnectAndReset(reason: String) {
        val cur = _state.value
        val hist = appendHistory(cur.statusHistory, CallStatus.DISCONNECTED)
        _state.value = cur.copy(
            status = CallStatus.DISCONNECTED,
            statusHistory = hist,
            statusNote = reason
        )
        autoResetJob?.cancel()
        autoResetJob = scope.launch {
            delay(1_200L)
            if (_state.value.status == CallStatus.DISCONNECTED) {
                _state.value = CallUiState()
            }
        }
    }

    fun toggleMic() {
        val next = !_state.value.micMuted
        voiceEngine.setMuted(next)
        _state.value = _state.value.copy(micMuted = next)
    }

    fun toggleSpeaker() {
        val next = !_state.value.speakerOn
        voiceEngine.configureAudioRouting(speakerOn = next)
        _state.value = _state.value.copy(speakerOn = next)
    }

    fun toggleCamera() {
        val next = !_state.value.cameraOn
        videoEngine.setCameraEnabled(next)
        _state.value = _state.value.copy(cameraOn = next)
    }

    fun notifyVideoServerListening() {
        val current = _state.value
        if (!current.isHostServer) return
        if (current.status != CallStatus.CONNECTING &&
            current.status != CallStatus.MEDIA_NEGOTIATING &&
            current.status != CallStatus.AUDIO_CONNECTED &&
            current.status != CallStatus.VIDEO_CONNECTED &&
            current.status != CallStatus.ACTIVE
        ) {
            return
        }
        scope.launch {
            val ready = JSONObject().apply {
                put("action", "VIDEO_SERVER_READY")
                put("callId", current.callId)
            }.toString()
            repository.sendCallSignal(current.peerId, ready)
        }
    }

    fun notifyVideoConnected() {
        updateStages { it.copy(videoTcpConnected = true) }
    }

    fun notifyVideoDecoderInitialized() {
        updateStages { it.copy(videoDecoderInitialized = true) }
    }

    fun notifyFirstVideoFrameRendered() {
        updateStages { it.copy(firstVideoFrameRendered = true) }
    }

    fun onVideoFallbackToAudioOnly(reason: String) {
        val cur = _state.value
        if (cur.status == CallStatus.IDLE || cur.status == CallStatus.FAILED || cur.status == CallStatus.DISCONNECTED) {
            return
        }
        val audioOnlyStages = cur.stages.copy(
            videoTcpConnected = false,
            videoDecoderInitialized = false,
            firstVideoFrameRendered = false
        )
        val audioReady = audioOnlyStages.voiceTransportConnected &&
            audioOnlyStages.audioCaptureInitialized &&
            audioOnlyStages.remoteAudioReceived
        val targetStatus = if (audioReady) CallStatus.ACTIVE else CallStatus.MEDIA_NEGOTIATING
        var nextHist = cur.statusHistory
        if (targetStatus != cur.status && CallStateMachine.isValidTransition(cur.status, targetStatus)) {
            nextHist = appendHistory(nextHist, targetStatus)
        }
        val connectedAt = if (targetStatus == CallStatus.ACTIVE && cur.connectedAtMs == 0L) {
            System.currentTimeMillis()
        } else {
            cur.connectedAtMs
        }
        _state.value = cur.copy(
            isVideo = false,
            status = targetStatus,
            statusHistory = nextHist,
            stages = audioOnlyStages,
            connectedAtMs = connectedAt,
            statusNote = "$reason (Switched to voice-only)"
        )
        repository.reportServiceError(reason)
    }

    private fun transitionTo(target: CallStatus, note: String? = null) {
        val cur = _state.value
        if (!CallStateMachine.isValidTransition(cur.status, target)) return
        _state.value = cur.copy(
            status = target,
            statusHistory = appendHistory(cur.statusHistory, target),
            statusNote = note ?: cur.statusNote
        )
    }

    private fun appendHistory(history: List<CallStatus>, next: CallStatus): List<CallStatus> =
        if (history.lastOrNull() == next) history else (history + next).takeLast(12)

    private fun updateStages(transform: (CallMediaStages) -> CallMediaStages) {
        val cur = _state.value
        if (cur.status == CallStatus.IDLE ||
            cur.status == CallStatus.RINGING ||
            cur.status == CallStatus.FAILED ||
            cur.status == CallStatus.DISCONNECTED
        ) {
            return
        }
        val nextStages = transform(cur.stages)
        val path = CallStateMachine.computeMediaProgression(cur.status, cur.isVideo, nextStages)
        var hist = cur.statusHistory
        for (step in path) {
            if (hist.lastOrNull() != step && CallStateMachine.isValidTransition(hist.lastOrNull() ?: cur.status, step)) {
                hist = appendHistory(hist, step)
            }
        }
        val nextStatus = path.last()
        val connectedAt = if (nextStatus == CallStatus.ACTIVE && cur.connectedAtMs == 0L) {
            System.currentTimeMillis()
        } else {
            cur.connectedAtMs
        }
        val note = computeStageStatusNote(nextStatus, cur.isVideo, cur.transportMode, nextStages)
        _state.value = cur.copy(
            status = nextStatus,
            statusHistory = hist,
            stages = nextStages,
            connectedAtMs = connectedAt,
            statusNote = note
        )
    }

    private fun computeStageStatusNote(
        status: CallStatus,
        isVideo: Boolean,
        mode: VoiceTransportMode,
        stages: CallMediaStages
    ): String {
        val linkLabel = if (mode == VoiceTransportMode.WIFI_DIRECT_UDP) "Wi-Fi Direct UDP" else "Nearby P2P"
        return when (status) {
            CallStatus.IDLE -> ""
            CallStatus.RINGING -> "Ringing ($linkLabel)…"
            CallStatus.CONNECTING -> "Connecting encrypted call session…"
            CallStatus.MEDIA_NEGOTIATING -> when {
                stages.audioCaptureInitialized -> "Mic ready · Waiting for authenticated remote audio…"
                stages.voiceTransportConnected -> "Transport ready ($linkLabel) · Initializing microphone…"
                else -> "Negotiating E2EE audio parameters…"
            }
            CallStatus.AUDIO_CONNECTED -> if (isVideo) {
                when {
                    stages.videoDecoderInitialized -> "Audio connected · Rendering first video frame…"
                    stages.videoTcpConnected -> "Audio connected · Starting H.264 decoder…"
                    else -> "Audio connected · Connecting Video TCP…"
                }
            } else {
                "Authenticated voice connected ($linkLabel)"
            }
            CallStatus.VIDEO_CONNECTED -> "First remote video frame rendered · Activating call…"
            CallStatus.ACTIVE -> if (isVideo) {
                "Encrypted Video + Voice Active ($linkLabel)"
            } else {
                "Encrypted Voice Active ($linkLabel)"
            }
            CallStatus.FAILED -> _state.value.failureReason ?: "Call media connection failed"
            CallStatus.DISCONNECTED -> "Disconnected"
        }
    }

    private suspend fun handleSignal(sig: IncomingCallSignal) {
        val obj = runCatching { JSONObject(sig.payloadJson) }.getOrNull() ?: return
        val action = obj.optString("action")
        val callId = obj.optString("callId")
        val current = _state.value

        when (action) {
            "WFD_PREPARE" -> {
                repository.registerWifiDirectIdentity()
                wifiDirect.discoverPeers()
            }

            "CALL_OFFER" -> {
                if (current.status == CallStatus.DISCONNECTED || current.status == CallStatus.FAILED) {
                    autoResetJob?.cancel()
                    _state.value = CallUiState()
                }
                if (_state.value.status != CallStatus.IDLE) {
                    val busy = JSONObject().put("action", "CALL_BUSY").put("callId", callId).toString()
                    repository.sendCallSignal(sig.fromDeviceId, busy)
                    return
                }
                val isVideo = obj.optBoolean("isVideo", false)
                val remoteIp = obj.optString("hostIp").takeIf { it.isNotBlank() }
                val remoteIsP2p = obj.optBoolean("isP2p", false)
                val remoteGroupFormed = obj.optBoolean("groupFormed", false)
                val remoteGroupOwnerIp = obj.optString("groupOwnerIp").takeIf { it.isNotBlank() }
                val aesKey = repository.derivePeerCallSessionKey(sig.fromDeviceId, callId)
                _state.value = CallUiState(
                    callId = callId,
                    peerId = sig.fromDeviceId,
                    peerName = sig.fromName,
                    isVideo = isVideo,
                    direction = CallDirection.INCOMING,
                    status = CallStatus.RINGING,
                    statusHistory = listOf(CallStatus.IDLE, CallStatus.RINGING),
                    startedAtMs = System.currentTimeMillis(),
                    speakerOn = isVideo,
                    cameraOn = isVideo,
                    remoteIp = remoteIp,
                    remoteIsP2p = remoteIsP2p,
                    remoteGroupFormed = remoteGroupFormed,
                    remoteGroupOwnerIp = remoteGroupOwnerIp,
                    isHostServer = false,
                    callAesKey = aesKey,
                    statusNote = if (isVideo) "Incoming Encrypted Video Call" else "Incoming Offline Encrypted Voice Call"
                )
                startRingtoneAndNotification(sig.fromName)
            }

            "CALL_ACCEPT" -> {
                if (current.callId == callId &&
                    current.status == CallStatus.RINGING &&
                    current.direction == CallDirection.OUTGOING
                ) {
                    ringTimeoutJob?.cancel()
                    transitionTo(CallStatus.CONNECTING, "Peer accepted · Verifying direct link…")

                    val remoteIp = obj.optString("hostIp").takeIf { it.isNotBlank() }
                    val remoteIsP2p = obj.optBoolean("isP2p", false)
                    val remoteGroupFormed = obj.optBoolean("groupFormed", false)
                    val remoteGroupOwnerIp = obj.optString("groupOwnerIp").takeIf { it.isNotBlank() }
                    val peerWantsUdp = obj.optString("transportMode", "NEARBY") == "UDP"
                    val videoAccepted = obj.optBoolean("videoAccepted", current.isVideo)
                    val localDeviceId = repository.getLocalDeviceId()
                    val aesKey = current.callAesKey ?: repository.derivePeerCallSessionKey(current.peerId, callId)
                    if (aesKey == null || localDeviceId.isBlank()) {
                        failCall("Call encryption session setup failed")
                        return
                    }

                    wifiDirect.refreshLocalIp()
                    val wfd = wifiDirect.state.value
                    val localIp = wfd.localP2pIp ?: wfd.localWlanIp
                    val localIsP2p = wfd.groupFormed && !wfd.localP2pIp.isNullOrBlank()
                    val useUdp = peerWantsUdp && isSafeReachableIpPair(
                        callId = callId,
                        localDeviceId = localDeviceId,
                        peerId = current.peerId,
                        callAesKey = aesKey,
                        localIp = localIp,
                        remoteIp = remoteIp,
                        localIsP2p = localIsP2p,
                        remoteIsP2p = remoteIsP2p,
                        localGroupFormed = wfd.groupFormed,
                        localGroupOwnerIp = wfd.groupOwnerIp,
                        remoteGroupFormed = remoteGroupFormed,
                        remoteGroupOwnerIp = remoteGroupOwnerIp
                    )

                    val activeVideo = current.isVideo && videoAccepted && useUdp
                    val fallbackNote = if (current.isVideo && !activeVideo) {
                        "Video negotiation fell back to encrypted voice-only"
                    } else null

                    beginAudioMedia(
                        callId = callId,
                        peerId = current.peerId,
                        aesKey = aesKey,
                        remoteIp = if (useUdp) remoteIp else null,
                        mode = if (useUdp) VoiceTransportMode.WIFI_DIRECT_UDP else VoiceTransportMode.NEARBY_BYTES,
                        isVideo = activeVideo,
                        overrideStatusNote = fallbackNote
                    )
                }
            }

            "VIDEO_SERVER_READY" -> {
                if (current.callId == callId && !current.isHostServer) {
                    _state.value = _state.value.copy(videoServerReady = true)
                }
            }

            "CALL_REJECT", "CALL_BUSY", "CALL_END" -> {
                if (current.callId == callId) {
                    ringTimeoutJob?.cancel()
                    stopRingtoneAndNotification()
                    wifiDirect.stopReachabilityProbeResponder()
                    voiceEngine.stop()
                    videoEngine.stop()
                    demoteForegroundService()
                    val outcome = when (action) {
                        "CALL_REJECT" -> "rejected"
                        "CALL_BUSY" -> "busy"
                        else -> if (current.connectedAtMs > 0L) "answered" else "missed"
                    }
                    persistCallLog(current, outcome)
                    val note = obj.optString("reason").takeIf { it.isNotBlank() } ?: when (action) {
                        "CALL_REJECT" -> "${current.peerName} declined the call"
                        "CALL_BUSY" -> "${current.peerName} is in another call"
                        else -> "Call ended by ${current.peerName}"
                    }
                    disconnectAndReset(note)
                }
            }
        }
    }

    private fun beginAudioMedia(
        callId: String,
        peerId: String,
        aesKey: ByteArray,
        remoteIp: String?,
        mode: VoiceTransportMode,
        isVideo: Boolean,
        overrideStatusNote: String? = null
    ) {
        val initialStages = CallMediaStages(signalingConnected = true)
        val cur = _state.value
        val nextHistory = appendHistory(
            appendHistory(cur.statusHistory, CallStatus.CONNECTING),
            CallStatus.MEDIA_NEGOTIATING
        )
        _state.value = cur.copy(
            status = CallStatus.MEDIA_NEGOTIATING,
            statusHistory = nextHistory,
            stages = initialStages,
            connectedAtMs = 0L,
            remoteIp = remoteIp,
            isVideo = isVideo,
            transportMode = mode,
            callAesKey = aesKey,
            videoServerReady = cur.isHostServer,
            failureReason = null,
            statusNote = overrideStatusNote ?: computeStageStatusNote(CallStatus.MEDIA_NEGOTIATING, isVideo, mode, initialStages)
        )
        voiceEngine.configureAudioRouting(speakerOn = isVideo)
        voiceEngine.start(
            scope = scope,
            callId = callId,
            callAesKey = aesKey,
            mode = mode,
            remoteHostIp = remoteIp,
            onSendNearbyFrame = { frameBytes ->
                repository.sendRawVoiceBytes(peerId, frameBytes)
            },
            onTransportReady = { activeMode ->
                scope.launch {
                    _state.value = _state.value.copy(transportMode = activeMode)
                    updateStages { it.copy(voiceTransportConnected = true) }
                }
            },
            onCaptureStarted = {
                scope.launch {
                    updateStages { it.copy(audioCaptureInitialized = true) }
                }
            },
            onFirstRemoteAudio = {
                scope.launch {
                    updateStages { it.copy(remoteAudioReceived = true) }
                }
            },
            onModeFallbackToNearby = { reason ->
                scope.launch {
                    _state.value = _state.value.copy(
                        transportMode = VoiceTransportMode.NEARBY_BYTES,
                        statusNote = reason
                    )
                    repository.reportServiceError(reason)
                }
            },
            onError = { err ->
                scope.launch {
                    if (_state.value.status == CallStatus.MEDIA_NEGOTIATING ||
                        _state.value.status == CallStatus.CONNECTING
                    ) {
                        failCall(err)
                    } else {
                        _state.value = _state.value.copy(statusNote = err)
                    }
                }
            }
        )
    }

    private fun startRingTimeout(callId: String) {
        ringTimeoutJob?.cancel()
        ringTimeoutJob = scope.launch {
            delay(20_000L)
            if (_state.value.callId == callId && _state.value.status == CallStatus.RINGING) {
                failCall("No answer (ringing timeout)")
            }
        }
    }

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun elevateForegroundService(isVideo: Boolean): Boolean {
        return try {
            val intent = Intent(context, NearChatForegroundService::class.java).apply {
                action = NearChatForegroundService.ACTION_ELEVATE_CALL
                putExtra(NearChatForegroundService.EXTRA_VIDEO, isVideo)
            }
            ContextCompat.startForegroundService(context, intent)
            true
        } catch (e: Exception) {
            repository.reportServiceError("Call service error: ${e.message}")
            false
        }
    }

    private fun demoteForegroundService() {
        try {
            val intent = Intent(context, NearChatForegroundService::class.java).apply {
                action = NearChatForegroundService.ACTION_START_MESH
            }
            ContextCompat.startForegroundService(context, intent)
        } catch (e: Exception) {
            repository.reportServiceError("Service update notice: ${e.message}")
        }
    }

    private suspend fun persistCallLog(current: CallUiState, outcome: String) {
        val dur = if (current.connectedAtMs > 0L) {
            ((System.currentTimeMillis() - current.connectedAtMs) / 1000L).toInt()
        } else 0
        repository.logCall(
            CallLogEntity(
                id = current.callId.ifBlank { UUID.randomUUID().toString() },
                peerId = current.peerId,
                peerName = current.peerName,
                direction = if (current.direction == CallDirection.OUTGOING) "outgoing" else "incoming",
                callType = if (current.isVideo) "video" else "voice",
                outcome = outcome,
                startedAt = current.startedAtMs,
                durationSec = dur
            )
        )
    }

    private fun startRingtoneAndNotification(callerName: String) {
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = RingtoneManager.getRingtone(context, uri)?.apply { play() }
        }
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context, 2002, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, NearChatApp.CHANNEL_INCOMING_CALL)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle("Incoming Offline Call")
            .setContentText(callerName)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(pending)
            .setFullScreenIntent(pending, true)
            .setOngoing(true)
            .build()
        val nm = context.getSystemService(NotificationManager::class.java)
        nm?.notify(2002, notif)
    }

    private fun stopRingtoneAndNotification() {
        runCatching { ringtone?.stop() }
        ringtone = null
        val nm = context.getSystemService(NotificationManager::class.java)
        nm?.cancel(2002)
    }
}
