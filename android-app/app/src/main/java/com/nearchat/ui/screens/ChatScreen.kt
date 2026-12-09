package com.nearchat.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.nearchat.data.db.MessageDeliveryStatus
import com.nearchat.data.db.MessageEntity
import com.nearchat.ui.viewmodel.NearChatViewModel
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    vm: NearChatViewModel,
    conversationId: String,
    onBack: () -> Unit
) {
    val profile by vm.profile.collectAsState()
    val peers by vm.peers.collectAsState()
    val conversations by vm.conversations.collectAsState()
    val messages by vm.observeMessages(conversationId).collectAsState(initial = emptyList())
    val activeTransfers by vm.activeTransfers.collectAsState()
    val wifiDirectState by vm.wifiDirectState.collectAsState()

    val conv = conversations.firstOrNull { it.id == conversationId }
    val peer = peers.firstOrNull { it.deviceId == conversationId }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val hasFastIpForVideo = !wifiDirectState.localP2pOrLanIp.isNullOrBlank() || !wifiDirectState.groupOwnerIp.isNullOrBlank()

    var draft by remember { mutableStateOf("") }
    var replyTarget by remember { mutableStateOf<MessageEntity?>(null) }
    var forwardTarget by remember { mutableStateOf<MessageEntity?>(null) }
    var showSafetyDialog by remember { mutableStateOf(false) }
    var isRecording by remember { mutableStateOf(false) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var voiceFile by remember { mutableStateOf<File?>(null) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            vm.showToast("Microphone permission denied — voice calls and voice notes disabled; text chat still works.")
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val mime = context.contentResolver.getType(uri).orEmpty()
            val kind = when {
                mime.startsWith("image/") -> "image"
                mime.startsWith("video/") -> "video"
                else -> "document"
            }
            vm.sendUriAttachment(conversationId, uri, kind)
        }
    }

    LaunchedEffect(conversationId, messages.size) {
        vm.markConversationRead(conversationId)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) }
                },
                title = {
                    Column {
                        Text(conv?.title ?: peer?.displayName ?: "Chat", fontWeight = FontWeight.Bold)
                        val verifyBadge = if (peer?.identityVerified == true) "Verified" else "Unverified"
                        val sub = when {
                            peer?.isTyping == true -> "typing…"
                            peer?.connected == true -> "Connected · E2EE ($verifyBadge)"
                            peer?.isRelayed == true -> "Mesh relayed (${peer.hopCount}h) · $verifyBadge"
                            peer != null -> "Out of range (messages queued) · $verifyBadge"
                            conversationId == "room:everyone" -> "Open public channel"
                            else -> "Encrypted Nearby Room"
                        }
                        Text(sub, style = MaterialTheme.typography.bodySmall)
                    }
                },
                actions = {
                    if (peer != null) {
                        IconButton(onClick = { vm.startCall(peer.deviceId, peer.displayName, false) }) {
                            Icon(Icons.Default.Call, "Voice Call")
                        }
                        val canAttemptVideo = wifiDirectState.p2pEnabled || hasFastIpForVideo
                        IconButton(
                            onClick = {
                                if (canAttemptVideo) {
                                    vm.startCall(peer.deviceId, peer.displayName, true)
                                } else {
                                    vm.showToast("Video needs Wi-Fi Direct or Wi-Fi hotspot enabled. Use Voice Call over Nearby.")
                                }
                            }
                        ) {
                            Icon(
                                Icons.Default.Videocam,
                                contentDescription = if (canAttemptVideo) "Video Call" else "Video needs Wi-Fi Direct/hotspot",
                                tint = if (canAttemptVideo) LocalContentColor.current else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
                            )
                        }
                        IconButton(onClick = { showSafetyDialog = true }) {
                            Icon(
                                if (peer.identityVerified) Icons.Default.VerifiedUser else Icons.Default.Shield,
                                "Safety Fingerprint"
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
        var roomPassInput by remember(conversationId) { mutableStateOf("") }
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            if (peer != null && !peer.identityVerified) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Identity Unverified — compare Safety Fingerprint before trusting.",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { showSafetyDialog = true }) {
                            Text("Verify")
                        }
                    }
                }
            }

            if (conv?.roomLocked == true) {
                Surface(color = MaterialTheme.colorScheme.errorContainer) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = roomPassInput,
                            onValueChange = { roomPassInput = it },
                            label = { Text("Enter Room Password") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(onClick = { vm.unlockRoom(conversationId, roomPassInput) }) {
                            Text("Unlock")
                        }
                    }
                }
            }

            activeTransfers.filter { it.conversationId == conversationId }.forEach { tr ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Sending ${tr.fileName}", style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(progress = { tr.progress }, modifier = Modifier.fillMaxWidth())
                    }
                    IconButton(onClick = { vm.cancelTransfer(tr.payloadId) }) {
                        Icon(Icons.Default.Close, "Cancel")
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(messages, key = { it.id }) { msg ->
                    val isMine = msg.senderId == profile.deviceId
                    MessageBubble(
                        msg = msg,
                        isMine = isMine,
                        onReply = { replyTarget = msg },
                        onForward = { forwardTarget = msg },
                        onCopy = { clipboard.setText(AnnotatedString(msg.text)) },
                        onRetry = { vm.retryMessage(msg.id) },
                        onDelete = { vm.deleteMessage(msg.id) }
                    )
                }
            }

            if (replyTarget != null) {
                Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Replying to ${replyTarget!!.senderName}: ${replyTarget!!.text}", maxLines = 1, modifier = Modifier.weight(1f))
                        IconButton(onClick = { replyTarget = null }) { Icon(Icons.Default.Close, null) }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(onClick = { filePicker.launch("*/*") }) {
                    Icon(Icons.Default.AttachFile, "Attach")
                }

                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it
                        if (peer != null) vm.sendTyping(peer.deviceId, it.isNotEmpty())
                    },
                    placeholder = { Text(if (isRecording) "Recording voice note…" else "Message (E2EE)") },
                    modifier = Modifier.weight(1f)
                )

                if (draft.isNotBlank()) {
                    IconButton(onClick = {
                        vm.sendMessage(
                            convId = conversationId,
                            text = draft,
                            replyToId = replyTarget?.id,
                            replyToSnippet = replyTarget?.text
                        )
                        draft = ""
                        replyTarget = null
                        if (peer != null) vm.sendTyping(peer.deviceId, false)
                    }) {
                        Icon(Icons.Default.Send, "Send")
                    }
                } else {
                    IconButton(onClick = {
                        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        if (!hasMic) {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            return@IconButton
                        }
                        if (!isRecording) {
                            val out = File(context.cacheDir, "voice_${System.currentTimeMillis()}.m4a")
                            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                MediaRecorder(context)
                            } else {
                                @Suppress("DEPRECATION")
                                MediaRecorder()
                            }
                            runCatching {
                                mr.setAudioSource(MediaRecorder.AudioSource.MIC)
                                mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                                mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                                mr.setOutputFile(out.absolutePath)
                                mr.prepare()
                                mr.start()
                                recorder = mr
                                voiceFile = out
                                isRecording = true
                            }.onFailure {
                                vm.showToast("Unable to start voice recording: ${it.message}")
                            }
                        } else {
                            runCatching { recorder?.stop() }
                            recorder?.release()
                            recorder = null
                            isRecording = false
                            voiceFile?.let { vm.sendFileDirect(conversationId, it, "voice_note") }
                        }
                    }) {
                        Icon(if (isRecording) Icons.Default.Stop else Icons.Default.Mic, "Voice Note")
                    }
                }
            }
        }
    }

    if (showSafetyDialog && peer != null) {
        val fp = peer.safetyFingerprint ?: "Key exchange pending"
        val qrBitmap = remember(fp) { generateQrBitmap(fp) }
        AlertDialog(
            onDismissRequest = { showSafetyDialog = false },
            title = {
                Text(if (peer.identityVerified) "Safety Fingerprint (Verified)" else "Safety Fingerprint (Unverified)")
            },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Compare in person with ${peer.displayName}:")
                    if (qrBitmap != null) {
                        Image(bitmap = qrBitmap.asImageBitmap(), contentDescription = "Safety QR", modifier = Modifier.size(180.dp))
                    }
                    Text(fp)
                }
            },
            confirmButton = {
                Button(onClick = {
                    vm.markPeerVerified(peer.deviceId, !peer.identityVerified)
                    showSafetyDialog = false
                }) {
                    Text(if (peer.identityVerified) "Clear Verification" else "Mark Verified")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSafetyDialog = false }) { Text("Close") }
            }
        )
    }

    if (forwardTarget != null) {
        AlertDialog(
            onDismissRequest = { forwardTarget = null },
            title = { Text("Forward to") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 260.dp)) {
                    items(conversations, key = { it.id }) { target ->
                        ListItem(
                            modifier = Modifier.clickable {
                                vm.sendMessage(target.id, forwardTarget!!.text, forwardedFrom = forwardTarget!!.senderName)
                                forwardTarget = null
                            },
                            headlineContent = { Text(target.title) }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { forwardTarget = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun MessageBubble(
    msg: MessageEntity,
    isMine: Boolean,
    onReply: () -> Unit,
    onForward: () -> Unit,
    onCopy: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val bgColor = if (msg.kind == "sos") {
        MaterialTheme.colorScheme.errorContainer
    } else if (isMine) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isMine) Alignment.End else Alignment.Start
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 290.dp)
                .background(bgColor, RoundedCornerShape(16.dp))
                .clickable { expanded = true }
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (msg.replyToSnippet != null) {
                    Text("↩ ${msg.replyToSnippet}", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                }
                if (msg.kind == "voice_note" && msg.attachmentPath != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = {
                            runCatching {
                                MediaPlayer().apply {
                                    setDataSource(msg.attachmentPath)
                                    prepare()
                                    start()
                                }
                            }
                        }) { Icon(Icons.Default.PlayArrow, "Play Voice Note") }
                        Text("Voice note")
                    }
                } else {
                    Text(msg.text)
                }
                val tick = when (msg.status) {
                    MessageDeliveryStatus.QUEUED -> "Queued"
                    MessageDeliveryStatus.PENDING -> "Pending"
                    MessageDeliveryStatus.SENT -> "✓"
                    MessageDeliveryStatus.DELIVERED -> "✓✓"
                    MessageDeliveryStatus.READ -> "✓✓ Read"
                    MessageDeliveryStatus.FAILED -> "Failed"
                }
                val hopText = if (msg.isRelayed) "Relayed ${msg.hopCount}h · " else "Direct · "
                Text("$hopText$tick", style = MaterialTheme.typography.labelSmall)
            }

            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(text = { Text("Reply") }, onClick = { expanded = false; onReply() })
                DropdownMenuItem(text = { Text("Forward") }, onClick = { expanded = false; onForward() })
                DropdownMenuItem(text = { Text("Copy") }, onClick = { expanded = false; onCopy() })
                if (isMine && msg.status == MessageDeliveryStatus.FAILED) {
                    DropdownMenuItem(text = { Text("Retry") }, onClick = { expanded = false; onRetry() })
                }
                DropdownMenuItem(text = { Text("Delete") }, onClick = { expanded = false; onDelete() })
            }
        }
    }
}

private fun generateQrBitmap(content: String): Bitmap? = try {
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 400, 400)
    Bitmap.createBitmap(400, 400, Bitmap.Config.RGB_565).apply {
        for (x in 0 until 400) {
            for (y in 0 until 400) {
                setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            }
        }
    }
} catch (_: Exception) {
    null
}
