package com.nearchat.ui.screens

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nearchat.call.CallDirection
import com.nearchat.call.CallStatus
import com.nearchat.data.audio.VoiceTransportMode
import com.nearchat.ui.viewmodel.NearChatViewModel
import kotlinx.coroutines.delay

@Composable
fun CallScreen(vm: NearChatViewModel) {
    val callState by vm.callState.collectAsState()
    val voiceQuality by vm.voiceQuality.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    var elapsedSec by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(callState.status, callState.connectedAtMs) {
        if (callState.status == CallStatus.ACTIVE && callState.connectedAtMs > 0L) {
            while (true) {
                elapsedSec = ((System.currentTimeMillis() - callState.connectedAtMs) / 1000L).toInt()
                delay(1000L)
            }
        } else {
            elapsedSec = 0
        }
    }

    val mediaPhase = callState.status == CallStatus.CONNECTING ||
        callState.status == CallStatus.MEDIA_NEGOTIATING ||
        callState.status == CallStatus.AUDIO_CONNECTED ||
        callState.status == CallStatus.VIDEO_CONNECTED ||
        callState.status == CallStatus.ACTIVE

    val isIncomingRinging =
        callState.status == CallStatus.RINGING && callState.direction == CallDirection.INCOMING

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B141A))
            .padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                callState.status.name,
                color = if (callState.status == CallStatus.FAILED) Color(0xFFFCA5A5) else Color(0xFF5EEAD4),
                style = MaterialTheme.typography.labelMedium
            )
            Spacer(Modifier.height(4.dp))
            Text(
                callState.peerName,
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White
            )
            Spacer(Modifier.height(6.dp))
            val timerText = if (callState.status == CallStatus.ACTIVE && callState.connectedAtMs > 0L) {
                "%02d:%02d · ${callState.statusNote}".format(elapsedSec / 60, elapsedSec % 60)
            } else {
                callState.failureReason ?: callState.statusNote
            }
            Text(timerText, color = Color.LightGray, style = MaterialTheme.typography.bodyMedium)
            if (mediaPhase) {
                Spacer(Modifier.height(4.dp))
                val modeTag = if (callState.transportMode == VoiceTransportMode.WIFI_DIRECT_UDP) "UDP" else "NEARBY"
                Text(
                    "[$modeTag] ${voiceQuality.modeLabel} · Loss ${voiceQuality.lossPercent}% · Jitter ${voiceQuality.jitterMs} ms",
                    color = Color(0xFF94A3B8),
                    style = MaterialTheme.typography.labelSmall
                )
                Spacer(Modifier.height(4.dp))
                val st = callState.stages
                val stageSummary = buildList {
                    add(if (st.signalingConnected) "Signal✓" else "Signal…")
                    add(if (st.voiceTransportConnected) "Transport✓" else "Transport…")
                    add(if (st.audioCaptureInitialized) "Mic✓" else "Mic…")
                    add(if (st.remoteAudioReceived) "RxAudio✓" else "RxAudio…")
                    if (callState.isVideo) {
                        add(if (st.videoTcpConnected) "VideoTCP✓" else "VideoTCP…")
                        add(if (st.videoDecoderInitialized) "Codec✓" else "Codec…")
                        add(if (st.firstVideoFrameRendered) "Frame✓" else "Frame…")
                    }
                }.joinToString(" · ")
                Text(
                    stageSummary,
                    color = Color(0xFF64748B),
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }

        if (callState.status == CallStatus.FAILED || callState.status == CallStatus.DISCONNECTED) {
            Surface(
                color = if (callState.status == CallStatus.FAILED) Color(0xFF450A0A) else Color(0xFF1E293B),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = if (callState.status == CallStatus.FAILED) "Call Connection Failed" else "Call Disconnected",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = callState.failureReason ?: callState.statusNote.ifBlank { "No media path available" },
                        color = Color(0xFFCBD5E1),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        } else if (callState.isVideo &&
            mediaPhase &&
            callState.stages.signalingConnected &&
            callState.remoteIp != null &&
            callState.callAesKey != null &&
            (callState.isHostServer || callState.videoServerReady)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 16.dp)
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)),
                    factory = { ctx ->
                        SurfaceView(ctx).apply {
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) {
                                    vm.videoEngine.startVideoSession(
                                        scope = scope,
                                        lifecycleOwner = lifecycleOwner,
                                        callId = callState.callId,
                                        callAesKey = callState.callAesKey!!,
                                        isHostServer = callState.isHostServer,
                                        remoteHostIp = callState.remoteIp!!,
                                        remoteSurface = holder.surface,
                                        onServerListening = {
                                            vm.callManager.notifyVideoServerListening()
                                        },
                                        onVideoConnected = {
                                            vm.callManager.notifyVideoConnected()
                                        },
                                        onDecoderInitialized = {
                                            vm.callManager.notifyVideoDecoderInitialized()
                                        },
                                        onFirstFrameRendered = {
                                            vm.callManager.notifyFirstVideoFrameRendered()
                                        },
                                        onFallbackAudioOnly = { reason ->
                                            vm.callManager.onVideoFallbackToAudioOnly(reason)
                                        }
                                    )
                                }
                                override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) = Unit
                                override fun surfaceDestroyed(h: SurfaceHolder) = vm.videoEngine.stop()
                            })
                        }
                    }
                )

                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.align(Alignment.TopStart).padding(12.dp)
                ) {
                    Text(
                        text = when {
                            !callState.cameraOn -> "Camera Paused"
                            callState.isVideoFlowing -> "Video Flowing · H.264 E2EE"
                            callState.stages.videoDecoderInitialized -> "Waiting for first video frame…"
                            callState.stages.videoTcpConnected -> "Video TCP Connected · Starting Codec…"
                            else -> "Connecting Video TCP…"
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when {
                isIncomingRinging -> {
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                        onClick = { vm.callManager.rejectIncomingCall() }
                    ) { Text("Decline") }
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669)),
                        onClick = { vm.callManager.acceptIncomingCall() }
                    ) { Text("Accept") }
                }
                callState.status == CallStatus.FAILED || callState.status == CallStatus.DISCONNECTED -> {
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155)),
                        onClick = { vm.callManager.dismissEndedCall() }
                    ) { Text("Close") }
                }
                else -> {
                    IconButton(onClick = { vm.callManager.toggleMic() }) {
                        Icon(
                            if (callState.micMuted) Icons.Default.MicOff else Icons.Default.Mic,
                            contentDescription = "Mute",
                            tint = Color.White
                        )
                    }
                    IconButton(onClick = { vm.callManager.toggleSpeaker() }) {
                        Icon(
                            if (callState.speakerOn) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                            contentDescription = "Speaker",
                            tint = Color.White
                        )
                    }
                    if (callState.isVideo) {
                        IconButton(onClick = { vm.callManager.toggleCamera() }) {
                            Icon(
                                if (callState.cameraOn) Icons.Default.Videocam else Icons.Default.VideocamOff,
                                contentDescription = "Camera",
                                tint = Color.White
                            )
                        }
                        IconButton(onClick = { vm.switchVideoCamera(lifecycleOwner) }) {
                            Icon(Icons.Default.FlipCameraAndroid, contentDescription = "Switch Camera", tint = Color.White)
                        }
                    }
                    FloatingActionButton(
                        containerColor = Color(0xFFDC2626),
                        onClick = { vm.callManager.endCall() }
                    ) {
                        Icon(Icons.Default.CallEnd, contentDescription = "End Call", tint = Color.White)
                    }
                }
            }
        }
    }
}
