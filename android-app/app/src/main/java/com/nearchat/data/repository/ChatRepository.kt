package com.nearchat.data.repository

import android.content.Context
import androidx.room.withTransaction
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import com.nearchat.data.audio.VoiceCallEngine
import com.nearchat.data.crypto.CryptoEngine
import com.nearchat.data.crypto.EncryptedPayloadBox
import com.nearchat.data.db.*
import com.nearchat.data.model.PacketType
import com.nearchat.data.model.WirePacket
import com.nearchat.data.transport.TransportEvent
import com.nearchat.data.transport.TransportManager
import com.nearchat.data.wifidirect.WifiDirectFallbackTransport
import com.nearchat.domain.mesh.MeshRouteEntry
import com.nearchat.domain.mesh.MeshRouter
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class UserProfilePrefs(
    val deviceId: String = "",
    val displayName: String = "",
    val avatarColorHex: Long = 0xFF0F766EL,
    val languageCode: String = "en",
    val darkTheme: Boolean = false,
    val nearbyEnabled: Boolean = true,
    val autoConnectTrusted: Boolean = true,
    val batterySaverMode: Boolean = false,
    val disappearingTimerSec: Long = 0L,
    val appLockPin: String = "",
    val anonymousMode: Boolean = false
)

data class PendingAuthDialog(
    val endpointId: String,
    val deviceId: String,
    val displayName: String,
    val authDigits: String
)

data class ActiveTransfer(
    val payloadId: Long,
    val endpointId: String,
    val conversationId: String,
    val fileName: String,
    val progress: Float
)

data class IncomingCallSignal(
    val fromDeviceId: String,
    val fromName: String,
    val endpointId: String,
    val payloadJson: String
)

data class IncomingFileMeta(
    val conversationId: String,
    val senderId: String,
    val senderName: String,
    val fileName: String,
    val mimeType: String,
    val kind: String,
    val transferId: String,
    val sha256: String,
    val fileSize: Long,
    val timestampMs: Long,
    val metaMessageId: String = ""
)

object AckType {
    const val DELIVERED = "DELIVERED"
    const val READ = "READ"
}

data class VerifiedAck(
    val ackType: String,
    val senderId: String,
    val recipientId: String,
    val conversationId: String,
    val ackSeq: Long,
    val messageIds: List<String>
)

data class VerifiedAckResult(
    val ack: VerifiedAck,
    val replayUpdate: com.nearchat.data.crypto.ReplayWindowResult
)

enum class RetryDecision {
    KEEP_WAITING_OFFLINE,
    DELIVERED_OR_GONE_REMOVE,
    EXHAUSTED_FAIL_REMOVE,
    RETRY_NOW
}

@Singleton
class ChatRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: NearChatDatabase,
    private val dataStore: DataStore<Preferences>,
    private val transport: TransportManager,
    private val meshRouter: MeshRouter,
    private val crypto: CryptoEngine,
    private val wifiDirect: WifiDirectFallbackTransport
) {
    companion object {
        const val EVERYONE_ROOM_ID = "room:everyone"
        const val MAX_FILE_BYTES = 25L * 1024L * 1024L // 25 MB safety limit
        const val MAX_ENCRYPTED_FILE_OVERHEAD = 1024L * 1024L
        const val DEFAULT_MAX_RETRIES = 5

        private val KEY_DEVICE_ID = stringPreferencesKey("device_id")
        private val KEY_DISPLAY_NAME = stringPreferencesKey("display_name")
        private val KEY_AVATAR_COLOR = longPreferencesKey("avatar_color")
        private val KEY_LANGUAGE = stringPreferencesKey("language_code")
        private val KEY_DARK_THEME = booleanPreferencesKey("dark_theme")
        private val KEY_NEARBY_ENABLED = booleanPreferencesKey("nearby_enabled")
        private val KEY_AUTO_CONNECT = booleanPreferencesKey("auto_connect_trusted")
        private val KEY_BATTERY_SAVER = booleanPreferencesKey("battery_saver")
        private val KEY_DISAPPEARING_SEC = longPreferencesKey("disappearing_sec")
        private val KEY_APP_PIN = stringPreferencesKey("app_pin")
        private val KEY_ANON_MODE = booleanPreferencesKey("anon_mode")

        fun sanitizeFileName(rawName: String): String {
            val base = rawName.substringAfterLast('/').substringAfterLast('\\')
            val clean = base.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.')
            return clean.ifBlank { "attachment.bin" }.take(80)
        }

        fun isValidIncomingFileSize(sizeBytes: Long): Boolean =
            sizeBytes in 1L..MAX_FILE_BYTES

        fun computeRetryBackoffMs(retryCount: Int): Long =
            8_000L shl retryCount.coerceIn(0, 4)

        fun evaluateRetryQueueEntry(
            status: MessageDeliveryStatus?,
            retryCount: Int,
            maxRetries: Int,
            hasAnyTransportConnection: Boolean
        ): RetryDecision {
            if (status == null || status == MessageDeliveryStatus.DELIVERED || status == MessageDeliveryStatus.READ) {
                return RetryDecision.DELIVERED_OR_GONE_REMOVE
            }
            if (!hasAnyTransportConnection) {
                return RetryDecision.KEEP_WAITING_OFFLINE
            }
            if (retryCount >= maxRetries) {
                return RetryDecision.EXHAUSTED_FAIL_REMOVE
            }
            return RetryDecision.RETRY_NOW
        }

        fun canonicalConversationId(
            deviceA: String,
            deviceB: String,
            explicitRoomId: String? = null
        ): String {
            if (!explicitRoomId.isNullOrBlank() && explicitRoomId.startsWith("room:")) {
                return explicitRoomId
            }
            val ordered = listOf(deviceA, deviceB).sorted()
            return "dm:${ordered[0]}|${ordered[1]}"
        }

        /**
         * Builds an AES-256-GCM authenticated & replay-protected ACK payload (`DELIVERED` or `READ`).
         * Forged or modified ACK packets fail GCM tag verification.
         */
        fun buildAuthenticatedAckPayload(
            crypto: CryptoEngine,
            aesKey: ByteArray,
            ackType: String,
            senderId: String,
            recipientId: String,
            conversationId: String,
            packetId: String,
            ackSeq: Long,
            messageIds: List<String>
        ): String {
            require(ackSeq > 0L) { "ACK sequence must be positive" }
            require(messageIds.isNotEmpty()) { "ACK messageIds must not be empty" }
            val idsArray = JSONArray().apply { messageIds.forEach { put(it) } }
            val inner = JSONObject().apply {
                put("ackType", ackType)
                put("senderId", senderId)
                put("recipientId", recipientId)
                put("conversationId", conversationId)
                put("ackSeq", ackSeq)
                put("messageIds", idsArray)
            }.toString().toByteArray(Charsets.UTF_8)

            val aad = "ACK|$ackType|$senderId|$recipientId|$conversationId|$ackSeq|$packetId"
                .toByteArray(Charsets.UTF_8)
            val encrypted = crypto.encryptBytes(aesKey, inner, aad)
            val cipherB64 = Base64.getEncoder().encodeToString(encrypted)

            return JSONObject().apply {
                put("v", 2)
                put("ackType", ackType)
                put("conversationId", conversationId)
                put("ackSeq", ackSeq)
                put("ciphertextB64", cipherB64)
            }.toString()
        }

        /**
         * Decrypts and strictly validates an incoming ACK packet:
         * - Rejects plaintext or unauthenticated legacy packets
         * - Verifies AES-256-GCM integrity + AAD binding (`ackType`, `senderId`, `recipientId`, `conversationId`, `ackSeq`, `packetId`)
         * - Enforces replay window protection via `CryptoEngine.evaluateReplayWindow`
         */
        fun verifyAndParseAuthenticatedAck(
            crypto: CryptoEngine,
            aesKey: ByteArray,
            expectedAckType: String,
            expectedSenderId: String,
            expectedRecipientId: String,
            expectedConversationId: String,
            packetId: String,
            payloadJson: String,
            currentHighestSeq: Long,
            currentWindowMask: Long
        ): VerifiedAckResult? {
            val outer = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return null
            if (outer.optInt("v", 0) != 2) return null
            val outerType = outer.optString("ackType")
            val outerConvId = outer.optString("conversationId")
            val ackSeq = outer.optLong("ackSeq", -1L)
            val cipherB64 = outer.optString("ciphertextB64")
            if (outerType != expectedAckType || outerConvId != expectedConversationId || cipherB64.isBlank()) {
                return null
            }

            val replayCheck = CryptoEngine.evaluateReplayWindow(ackSeq, currentHighestSeq, currentWindowMask)
            if (!replayCheck.accepted) {
                return null
            }

            val aad = "ACK|$expectedAckType|$expectedSenderId|$expectedRecipientId|$expectedConversationId|$ackSeq|$packetId"
                .toByteArray(Charsets.UTF_8)
            val cipherBytes = runCatching { Base64.getDecoder().decode(cipherB64) }.getOrNull() ?: return null
            val plainBytes = runCatching { crypto.decryptBytes(aesKey, cipherBytes, aad) }.getOrNull() ?: return null
            val inner = runCatching { JSONObject(String(plainBytes, Charsets.UTF_8)) }.getOrNull() ?: return null

            if (inner.optString("ackType") != expectedAckType) return null
            if (inner.optString("senderId") != expectedSenderId) return null
            if (inner.optString("recipientId") != expectedRecipientId) return null
            if (inner.optString("conversationId") != expectedConversationId) return null
            if (inner.optLong("ackSeq", -1L) != ackSeq) return null

            val arr = inner.optJSONArray("messageIds") ?: return null
            val ids = buildList {
                for (i in 0 until arr.length()) {
                    val id = arr.optString(i)
                    if (id.isNotBlank()) add(id)
                }
            }
            if (ids.isEmpty()) return null

            return VerifiedAckResult(
                ack = VerifiedAck(
                    ackType = expectedAckType,
                    senderId = expectedSenderId,
                    recipientId = expectedRecipientId,
                    conversationId = expectedConversationId,
                    ackSeq = ackSeq,
                    messageIds = ids
                ),
                replayUpdate = replayCheck
            )
        }

        /**
         * Encrypts sensitive FILE_META fields (fileName, fileSize, mimeType, sha256, kind, conversationId)
         * using peer X25519 + AES-256-GCM. Only routing IDs (`payloadId`, `transferId`) remain outside ciphertext.
         */
        fun buildEncryptedFileMetaJson(
            crypto: CryptoEngine,
            aesKey: ByteArray,
            senderId: String,
            recipientId: String,
            payloadId: Long,
            transferId: String,
            fileName: String,
            fileSize: Long,
            mimeType: String,
            sha256: String,
            kind: String,
            conversationId: String
        ): String {
            val safeName = sanitizeFileName(fileName)
            val sensitiveInner = JSONObject().apply {
                put("fileName", safeName)
                put("fileSize", fileSize)
                put("mimeType", mimeType)
                put("sha256", sha256)
                put("kind", kind)
                put("conversationId", conversationId)
            }.toString().toByteArray(Charsets.UTF_8)

            val aad = "FILE_META|$senderId|$recipientId|$transferId|$payloadId".toByteArray(Charsets.UTF_8)
            val encrypted = crypto.encryptBytes(aesKey, sensitiveInner, aad)
            val cipherB64 = Base64.getEncoder().encodeToString(encrypted)

            return JSONObject().apply {
                put("payloadId", payloadId)
                put("transferId", transferId)
                put("metaCiphertextB64", cipherB64)
            }.toString()
        }

        fun parseEncryptedFileMetaJson(
            crypto: CryptoEngine,
            aesKey: ByteArray,
            senderId: String,
            senderName: String,
            recipientId: String,
            payloadJson: String,
            timestampMs: Long,
            metaMessageId: String = ""
        ): Pair<Long, IncomingFileMeta>? {
            val outer = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return null
            val payloadId = outer.optLong("payloadId", -1L)
            val transferId = outer.optString("transferId")
            val cipherB64 = outer.optString("metaCiphertextB64")
            if (payloadId == -1L || transferId.isBlank() || cipherB64.isBlank()) return null

            val aad = "FILE_META|$senderId|$recipientId|$transferId|$payloadId".toByteArray(Charsets.UTF_8)
            val plainBytes = runCatching {
                crypto.decryptBytes(aesKey, Base64.getDecoder().decode(cipherB64), aad)
            }.getOrNull() ?: return null

            val inner = runCatching { JSONObject(String(plainBytes, Charsets.UTF_8)) }.getOrNull() ?: return null
            val sha256 = inner.optString("sha256")
            if (!sha256.matches(Regex("[0-9a-f]{64}"))) return null
            val fileSize = inner.optLong("fileSize", -1L)
            if (!isValidIncomingFileSize(fileSize)) return null

            val meta = IncomingFileMeta(
                conversationId = inner.optString("conversationId", senderId),
                senderId = senderId,
                senderName = senderName,
                fileName = sanitizeFileName(inner.optString("fileName", "attachment.bin")),
                mimeType = inner.optString("mimeType", "application/octet-stream").take(120),
                kind = inner.optString("kind", "document"),
                transferId = transferId,
                sha256 = sha256,
                fileSize = fileSize,
                timestampMs = timestampMs,
                metaMessageId = metaMessageId
            )
            return payloadId to meta
        }
    }

    private val dao = database.dao()
    private val deliveryMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val endpointToDeviceId = ConcurrentHashMap<String, String>()
    private val deviceToEndpointId = ConcurrentHashMap<String, String>()
    private val connectedEndpoints = ConcurrentHashMap.newKeySet<String>()
    private data class OutgoingFile(val messageId: String, val tempFile: File)

    private val pendingOutgoingFiles = ConcurrentHashMap<Long, OutgoingFile>()
    private val pendingIncomingMeta = ConcurrentHashMap<Pair<String, Long>, IncomingFileMeta>()
    private val pendingUnmatchedFiles = ConcurrentHashMap<Pair<String, Long>, Pair<Long, File>>()
    private val roomReplayWindows = ConcurrentHashMap<String, Pair<Long, Long>>()
    private val roomShareReplayWindows = ConcurrentHashMap<String, Pair<Long, Long>>()
    private val roomOutgoingSeq = ConcurrentHashMap<String, Long>()
    private val everyoneRateLimiter = ConcurrentHashMap<String, MutableList<Long>>()

    private val _pendingAuthDialog = MutableStateFlow<PendingAuthDialog?>(null)
    val pendingAuthDialog: StateFlow<PendingAuthDialog?> = _pendingAuthDialog.asStateFlow()

    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val errors: SharedFlow<String> = _errors.asSharedFlow()

    private val _activeTransfers = MutableStateFlow<List<ActiveTransfer>>(emptyList())
    val activeTransfers: StateFlow<List<ActiveTransfer>> = _activeTransfers.asStateFlow()

    private val _meshRoutes = MutableStateFlow<List<MeshRouteEntry>>(emptyList())
    val meshRoutes: StateFlow<List<MeshRouteEntry>> = _meshRoutes.asStateFlow()

    private val _callSignals = MutableSharedFlow<IncomingCallSignal>(extraBufferCapacity = 32)
    val callSignals: SharedFlow<IncomingCallSignal> = _callSignals.asSharedFlow()

    private val _incomingVoiceFrames = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    val incomingVoiceFrames: SharedFlow<ByteArray> = _incomingVoiceFrames.asSharedFlow()

    val profileFlow: Flow<UserProfilePrefs> = dataStore.data.map { p ->
        UserProfilePrefs(
            deviceId = p[KEY_DEVICE_ID].orEmpty(),
            displayName = p[KEY_DISPLAY_NAME].orEmpty(),
            avatarColorHex = p[KEY_AVATAR_COLOR] ?: 0xFF0F766EL,
            languageCode = p[KEY_LANGUAGE] ?: "en",
            darkTheme = p[KEY_DARK_THEME] ?: false,
            nearbyEnabled = p[KEY_NEARBY_ENABLED] ?: true,
            autoConnectTrusted = p[KEY_AUTO_CONNECT] ?: true,
            batterySaverMode = p[KEY_BATTERY_SAVER] ?: false,
            disappearingTimerSec = p[KEY_DISAPPEARING_SEC] ?: 0L,
            appLockPin = p[KEY_APP_PIN].orEmpty(),
            anonymousMode = p[KEY_ANON_MODE] ?: false
        )
    }

    val conversationsFlow = dao.observeConversations()
    val peersFlow = dao.observePeers()
    val callsFlow = dao.observeCalls()
    val meshLogsFlow = dao.observeMeshLogs()
    val pendingCountFlow = dao.observePendingCount()

    fun observeMessages(convId: String) = dao.observeMessages(convId)

    init {
        scope.launch {
            cleanupOrphanedTempFiles()
            dao.resetAllPeersDisconnected()
            ensureEveryoneRoom()
            processDuePendingRetries(System.currentTimeMillis())
            collectTransportEvents()
        }
        scope.launch {
            while (isActive) {
                delay(3_000L)
                val now = System.currentTimeMillis()
                dao.purgeExpiredMessages(now)
                cleanupStaleIncomingTransfers(now)
                _meshRoutes.value = meshRouter.getRoutes(now)
                processDuePendingRetries(now)
            }
        }
    }

    private fun cleanupStaleIncomingTransfers(nowMs: Long) {
        val maxAgeMs = 5 * 60_000L
        val expiredFiles = pendingUnmatchedFiles.entries.filter { nowMs - it.value.first > maxAgeMs }
        expiredFiles.forEach { entry ->
            pendingUnmatchedFiles.remove(entry.key)?.second?.delete()
        }
        val expiredMeta = pendingIncomingMeta.entries.filter { nowMs - it.value.timestampMs > maxAgeMs }
        expiredMeta.forEach { entry ->
            pendingIncomingMeta.remove(entry.key)
        }
    }

    private fun cleanupOrphanedTempFiles() {
        runCatching {
            context.cacheDir.listFiles()?.forEach { f ->
                if (f.name.startsWith("enc_") || f.name.startsWith("send_")) {
                    f.delete()
                }
            }
        }
    }

    fun reportServiceError(message: String) {
        _errors.tryEmit(message)
    }

    private suspend fun ensureEveryoneRoom() {
        if (dao.getConversation(EVERYONE_ROOM_ID) == null) {
            dao.upsertConversation(
                ConversationEntity(
                    id = EVERYONE_ROOM_ID,
                    isRoom = true,
                    title = "Everyone Nearby",
                    peerDeviceId = null,
                    roomPasswordHash = null,
                    roomKeyB64 = null,
                    pinned = true,
                    muted = false,
                    unreadCount = 0,
                    lastMessageText = "Open public nearby channel (unauthenticated broadcast)",
                    lastMessageAt = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun saveOnboardingProfile(displayName: String, avatarColorHex: Long, languageCode: String) {
        val id = UUID.randomUUID().toString()
        crypto.getOrCreateIdentity()
        dataStore.edit { prefs ->
            prefs[KEY_DEVICE_ID] = id
            prefs[KEY_DISPLAY_NAME] = displayName.trim()
            prefs[KEY_AVATAR_COLOR] = avatarColorHex
            prefs[KEY_LANGUAGE] = languageCode
        }
    }

    suspend fun updateProfileSettings(transform: (MutablePreferences) -> Unit) {
        dataStore.edit { transform(it) }
    }

    suspend fun rotateIdentityKey(): String {
        val prof = profileFlow.first()
        val fresh = crypto.rotateIdentity()
        if (prof.deviceId.isNotBlank()) {
            val announce = buildKeyAnnouncePacket(prof, fresh.publicKey)
            broadcastToConnectedEndpoints(announce.toJsonBytes())
        }
        return crypto.encodeKeyB64(fresh.publicKey)
    }

    suspend fun markPeerIdentityVerified(peerDeviceId: String, verified: Boolean) {
        val peer = dao.getPeer(peerDeviceId) ?: return
        dao.upsertPeer(peer.copy(identityVerified = verified, trusted = verified || peer.connected))
    }

    suspend fun getPeerWifiP2pMac(peerDeviceId: String): String? =
        WifiDirectFallbackTransport.normalizeValidMac(dao.getPeer(peerDeviceId)?.wifiP2pMac)

    suspend fun registerWifiDirectIdentity() {
        val prof = profileFlow.first()
        if (prof.deviceId.isNotBlank()) {
            wifiDirect.registerLocalService(prof.deviceId, effectiveName(prof))
        }
    }

    suspend fun startNearbyRadio() {
        val prof = profileFlow.first()
        if (prof.deviceId.isBlank() || !prof.nearbyEnabled) return
        val advertisedName = if (prof.anonymousMode) "Anon-${prof.deviceId.take(4)}" else prof.displayName
        wifiDirect.registerLocalService(prof.deviceId, advertisedName)
        transport.startDiscoveryAndAdvertising(advertisedName, prof.deviceId, prof.batterySaverMode)
    }

    suspend fun stopNearbyRadio() {
        transport.stopAll()
        connectedEndpoints.clear()
        deviceToEndpointId.clear()
        dao.resetAllPeersDisconnected()
    }

    suspend fun requestConnection(peerDeviceId: String) {
        val prof = profileFlow.first()
        val peer = dao.getPeer(peerDeviceId) ?: return
        val ep = peer.endpointId ?: return
        val localIdentity = "${prof.deviceId}|${effectiveName(prof)}"
        transport.requestConnection(ep, localIdentity)
    }

    suspend fun acceptPendingConnection() {
        val dialog = _pendingAuthDialog.value ?: return
        _pendingAuthDialog.value = null
        transport.acceptConnection(dialog.endpointId)
    }

    suspend fun rejectPendingConnection() {
        val dialog = _pendingAuthDialog.value ?: return
        _pendingAuthDialog.value = null
        transport.rejectConnection(dialog.endpointId)
    }

    suspend fun getLocalDeviceId(): String = profileFlow.first().deviceId

    suspend fun derivePeerCallSessionKey(peerDeviceId: String, callId: String): ByteArray? {
        val prof = profileFlow.first()
        val peer = dao.getPeer(peerDeviceId) ?: return null
        val pubB64 = peer.publicKeyB64 ?: return null
        if (prof.deviceId.isBlank()) return null
        return runCatching {
            val myKeys = crypto.getOrCreateIdentity()
            crypto.deriveCallSessionAesKey(
                myPrivateKey = myKeys.privateKey,
                peerPublicKey = crypto.decodeKeyB64(pubB64),
                myDeviceId = prof.deviceId,
                peerDeviceId = peer.deviceId,
                callId = callId
            )
        }.getOrNull()
    }

    /**
     * Zero-DB-query O(1) lookup using cached `deviceToEndpointId` for real-time 40 ms audio frames.
     */
    suspend fun sendRawVoiceBytes(peerDeviceId: String, frameBytes: ByteArray) {
        val ep = deviceToEndpointId[peerDeviceId] ?: return
        if (!connectedEndpoints.contains(ep)) return
        runCatching { transport.sendBytes(ep, frameBytes) }
    }

    private suspend fun advanceMessageStatus(msgId: String, nextStatus: MessageDeliveryStatus) {
        val existing = dao.getMessage(msgId) ?: return
        if (!DeliveryStatusTransitions.canAdvance(existing.status, nextStatus)) return
        dao.updateMessageStatus(msgId, nextStatus)
        dao.updatePreviewStatus(existing.conversationId, existing.timestamp, nextStatus)
    }

    suspend fun sendTextMessage(
        conversationId: String,
        text: String,
        replyToId: String? = null,
        replyToSnippet: String? = null,
        forwardedFrom: String? = null,
        existingRoomMessageId: String? = null
    ): Result<Unit> {
        val prof = profileFlow.first()
        if (prof.deviceId.isBlank()) return Result.failure(IllegalStateException("Profile not initialized"))
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return Result.failure(IllegalArgumentException("Empty message"))

        val conv = dao.getConversation(conversationId)
        val isRoom = conversationId.startsWith("room:") || (conv?.isRoom == true)
        val msgId = existingRoomMessageId?.takeIf { isRoom } ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val expiresAt = if (prof.disappearingTimerSec > 0) now + prof.disappearingTimerSec * 1000L else null

        val innerJson = JSONObject().apply {
            put("kind", "text")
            put("text", cleanText)
            if (replyToId != null) put("replyToId", replyToId)
            if (replyToSnippet != null) put("replyToSnippet", replyToSnippet)
            if (forwardedFrom != null) put("forwardedFrom", forwardedFrom)
            if (expiresAt != null) put("expiresAt", expiresAt)
        }.toString()

        if (!isRoom) {
            val peer = dao.getPeer(conversationId)
                ?: return Result.failure(IllegalStateException("Peer record not found"))
            val peerPubB64 = peer.publicKeyB64
                ?: return Result.failure(IllegalStateException("Encryption error: Peer X25519 key not exchanged yet. Wait for handshake or reconnect."))

            if (peer.blocked) return Result.failure(IllegalStateException("Peer is blocked"))
            val seq = database.withTransaction {
                val current = dao.getPeer(peer.deviceId)
                    ?: return@withTransaction null
                val next = current.nextOutgoingSeq.coerceAtLeast(1L)
                dao.updateOutgoingMessageSequence(peer.deviceId, Math.addExact(next, 1L))
                next
            } ?: return Result.failure(IllegalStateException("Peer record not found"))
            val box: EncryptedPayloadBox = try {
                val myKeys = crypto.getOrCreateIdentity()
                val aesKey = crypto.derivePeerAesKey(
                    myPrivateKey = myKeys.privateKey,
                    peerPublicKey = crypto.decodeKeyB64(peerPubB64),
                    myDeviceId = prof.deviceId,
                    peerDeviceId = peer.deviceId
                )
                crypto.encrypt(aesKey, innerJson.toByteArray(Charsets.UTF_8), prof.deviceId, peer.deviceId, seq)
            } catch (e: Exception) {
                return Result.failure(IllegalStateException("Encryption failed: ${e.message}. Private message was NOT sent."))
            }

            val payloadJson = JSONObject().apply {
                put("ciphertextB64", box.ciphertextB64)
                put("seqNumber", box.seqNumber)
            }.toString()

            val wire = WirePacket(
                type = PacketType.CHAT_MESSAGE,
                packetId = msgId,
                originId = prof.deviceId,
                originName = effectiveName(prof),
                targetId = peer.deviceId,
                ttl = MeshRouter.MAX_TTL,
                hopCount = 0,
                trail = listOf(prof.deviceId),
                timestampMs = now,
                payloadJson = payloadJson
            )

            val entity = MessageEntity(
                id = msgId,
                conversationId = conversationId,
                senderId = prof.deviceId,
                senderName = effectiveName(prof),
                recipientId = peer.deviceId,
                kind = "text",
                text = cleanText,
                attachmentPath = null,
                attachmentName = null,
                replyToId = replyToId,
                replyToSnippet = replyToSnippet,
                forwardedFrom = forwardedFrom,
                timestamp = now,
                status = MessageDeliveryStatus.QUEUED,
                isRelayed = false,
                hopCount = 0,
                encrypted = true,
                seqNumber = seq,
                expiresAt = expiresAt
            )
            deliveryMutex.withLock {
                database.withTransaction {
                    dao.insertMessage(entity)
                    updateConvPreview(conversationId, peer.displayName, false, cleanText, now, MessageDeliveryStatus.QUEUED)
                    dao.enqueuePendingPacket(
                        PendingPacketEntity(
                            packetId = msgId,
                            targetDeviceId = peer.deviceId,
                            wireJson = wire.toJsonString(),
                            createdAt = now,
                            maxRetries = DEFAULT_MAX_RETRIES
                        )
                    )
                }
            }
            processDuePendingRetries(now)
            return Result.success(Unit)

        } else {
            if (conv?.roomLocked == true) {
                return Result.failure(IllegalStateException("This private room is password-locked. Unlock it first."))
            }
            val roomKey = resolveRoomAesKey(conversationId)
                ?: return Result.failure(IllegalStateException("Private room key not received yet. Ask room creator to share key."))

            val seq = roomOutgoingSeq.compute(conversationId) { _, cur -> (cur ?: 0L) + 1L } ?: 1L
            val box = crypto.encrypt(roomKey, innerJson.toByteArray(Charsets.UTF_8), prof.deviceId, conversationId, seq)
            val payloadJson = JSONObject().apply {
                put("ciphertextB64", box.ciphertextB64)
                put("seqNumber", box.seqNumber)
            }.toString()

            val wire = WirePacket(
                type = PacketType.CHAT_MESSAGE,
                packetId = msgId,
                originId = prof.deviceId,
                originName = effectiveName(prof),
                targetId = conversationId,
                ttl = MeshRouter.MAX_TTL,
                hopCount = 0,
                trail = listOf(prof.deviceId),
                timestampMs = now,
                payloadJson = payloadJson
            )
            meshRouter.markAndCheckDuplicate(msgId)
            val initialStatus = if (broadcastToConnectedEndpoints(wire.toJsonBytes())) {
                MessageDeliveryStatus.SENT
            } else {
                MessageDeliveryStatus.FAILED
            }
            val entity = MessageEntity(
                id = msgId,
                conversationId = conversationId,
                senderId = prof.deviceId,
                senderName = effectiveName(prof),
                recipientId = conversationId,
                kind = "text",
                text = cleanText,
                attachmentPath = null,
                attachmentName = null,
                replyToId = replyToId,
                replyToSnippet = replyToSnippet,
                forwardedFrom = forwardedFrom,
                timestamp = now,
                status = initialStatus,
                isRelayed = false,
                hopCount = 0,
                encrypted = conversationId != EVERYONE_ROOM_ID,
                seqNumber = seq,
                expiresAt = expiresAt
            )
            dao.insertMessage(entity)
            updateConvPreview(conversationId, conv?.title ?: "Nearby Room", true, cleanText, now, initialStatus)
            return if (initialStatus == MessageDeliveryStatus.SENT) Result.success(Unit)
            else Result.failure(IllegalStateException("No room message was transmitted. Retry when peers are connected."))
        }
    }

    suspend fun unlockPrivateRoom(roomId: String, passphrase: String): Boolean {
        val conv = dao.getConversation(roomId) ?: return false
        val expectedHash = conv.roomPasswordHash ?: return true
        val inputHash = crypto.sha256Hex(passphrase.trim())
        if (inputHash != expectedHash) return false
        val unlockedKey = conv.pendingRoomKeyB64 ?: conv.roomKeyB64
        dao.upsertConversation(
            conv.copy(
                roomKeyB64 = unlockedKey,
                pendingRoomKeyB64 = null,
                roomLocked = false,
                lastMessageText = "Room unlocked (256-bit key active)"
            )
        )
        return true
    }

    suspend fun sendFileAttachment(
        conversationId: String,
        file: File,
        kind: String,
        mimeType: String = "application/octet-stream"
    ): Result<Unit> = deliveryMutex.withLock {
        sendAttachment(conversationId, file, kind, mimeType, UUID.randomUUID().toString())
    }

    private suspend fun sendAttachment(
        conversationId: String,
        file: File,
        kind: String,
        mimeType: String,
        msgId: String
    ): Result<Unit> {
        val prof = profileFlow.first()
        val peer = dao.getPeer(conversationId)
            ?: return Result.failure(IllegalStateException("Direct peer required for encrypted file transfer"))
        if (peer.blocked) return Result.failure(IllegalStateException("Peer is blocked"))
        val endpointId = peer.endpointId
        if (endpointId == null || !connectedEndpoints.contains(endpointId)) {
            return Result.failure(IllegalStateException("Peer must be connected directly to transfer files"))
        }
        val peerPubB64 = peer.publicKeyB64
            ?: return Result.failure(IllegalStateException("Encryption error: Peer X25519 key not exchanged yet. Encrypted file NOT sent."))

        if (!file.exists() || file.length() <= 0L) {
            return Result.failure(IllegalArgumentException("Attachment file is empty or unreadable"))
        }
        if (file.length() > MAX_FILE_BYTES) {
            return Result.failure(IllegalArgumentException("File exceeds 25 MB offline transfer limit"))
        }

        val storedFile = File(File(context.filesDir, "outgoing/$msgId"), sanitizeFileName(file.name))
        var encTempFile: File? = null
        var payloadId: Long = -1L
        return try {
            if (file != storedFile) {
                storedFile.parentFile?.mkdirs()
                file.copyTo(storedFile, overwrite = true)
            }
            val safeName = storedFile.name
            val plainBytes = storedFile.readBytes()
            require(isValidIncomingFileSize(plainBytes.size.toLong())) { "Invalid attachment size" }
            val sha256 = crypto.sha256HexBytes(plainBytes)
            val transferId = UUID.randomUUID().toString()
            val fileAad = "FILE|${prof.deviceId}|${peer.deviceId}|$transferId|$sha256".toByteArray(Charsets.UTF_8)

            val myKeys = crypto.getOrCreateIdentity()
            val aesKey = crypto.derivePeerAesKey(
                myPrivateKey = myKeys.privateKey,
                peerPublicKey = crypto.decodeKeyB64(peerPubB64),
                myDeviceId = prof.deviceId,
                peerDeviceId = peer.deviceId
            )
            val encryptedBytes = crypto.encryptBytes(aesKey, plainBytes, fileAad)
            val tempEnc = File(context.cacheDir, "enc_${transferId}.bin").apply {
                writeBytes(encryptedBytes)
            }
            encTempFile = tempEnc

            val startedAt = System.currentTimeMillis()
            database.withTransaction {
                dao.insertMessage(
                    MessageEntity(
                        id = msgId,
                        conversationId = conversationId,
                        senderId = prof.deviceId,
                        senderName = effectiveName(prof),
                        recipientId = peer.deviceId,
                        kind = kind,
                        text = safeName,
                        attachmentPath = storedFile.absolutePath,
                        attachmentName = safeName,
                        replyToId = null,
                        replyToSnippet = null,
                        forwardedFrom = null,
                        timestamp = startedAt,
                        status = MessageDeliveryStatus.QUEUED,
                        isRelayed = false,
                        hopCount = 0,
                        encrypted = true,
                        seqNumber = startedAt,
                        expiresAt = null
                    )
                )
                dao.enqueuePendingPacket(
                    PendingPacketEntity(
                        packetId = msgId,
                        targetDeviceId = peer.deviceId,
                        wireJson = "",
                        createdAt = startedAt,
                        nextRetryAt = startedAt + 5 * 60_000L
                    )
                )
                updateConvPreview(conversationId, peer.displayName, false, safeName, startedAt, MessageDeliveryStatus.QUEUED)
            }
            payloadId = transport.sendFile(endpointId, tempEnc)
            pendingOutgoingFiles[payloadId] = OutgoingFile(msgId, tempEnc)
            _activeTransfers.value = _activeTransfers.value + ActiveTransfer(payloadId, endpointId, conversationId, safeName, 0f)

            val encryptedMetaJson = buildEncryptedFileMetaJson(
                crypto = crypto,
                aesKey = aesKey,
                senderId = prof.deviceId,
                recipientId = peer.deviceId,
                payloadId = payloadId,
                transferId = transferId,
                fileName = safeName,
                fileSize = plainBytes.size.toLong(),
                mimeType = mimeType,
                sha256 = sha256,
                kind = kind,
                conversationId = conversationId
            )

            val wire = WirePacket(
                type = PacketType.FILE_META,
                packetId = msgId,
                originId = prof.deviceId,
                originName = effectiveName(prof),
                targetId = peer.deviceId,
                ttl = 1,
                hopCount = 0,
                trail = listOf(prof.deviceId),
                timestampMs = System.currentTimeMillis(),
                payloadJson = encryptedMetaJson
            )
            database.withTransaction {
                dao.enqueuePendingPacket(
                    PendingPacketEntity(
                        packetId = msgId,
                        targetDeviceId = peer.deviceId,
                        wireJson = wire.toJsonString(),
                        createdAt = wire.timestampMs,
                        nextRetryAt = wire.timestampMs + 5 * 60_000L
                    )
                )
            }
            transport.sendBytes(endpointId, wire.toJsonBytes())
            advanceMessageStatus(msgId, MessageDeliveryStatus.SENT)
            Result.success(Unit)
        } catch (e: Exception) {
            if (payloadId != -1L) {
                runCatching { transport.cancelPayload(payloadId) }
                pendingOutgoingFiles.remove(payloadId)
                _activeTransfers.value = _activeTransfers.value.filterNot { it.payloadId == payloadId }
            }
            encTempFile?.delete()
            val pending = dao.getPendingPacket(msgId)
            if (pending != null) {
                database.withTransaction {
                    advanceMessageStatus(msgId, MessageDeliveryStatus.FAILED)
                    dao.enqueuePendingPacket(pending.copy(nextRetryAt = Long.MAX_VALUE))
                }
            } else if (dao.getMessage(msgId) == null) {
                storedFile.delete()
            }
            Result.failure(e)
        }
    }

    suspend fun cancelFileTransfer(payloadId: Long) {
        transport.cancelPayload(payloadId)
        finishOutgoingFile(payloadId, succeeded = false)
    }

    private suspend fun finishOutgoingFile(payloadId: Long, succeeded: Boolean) = deliveryMutex.withLock {
        val outgoing = pendingOutgoingFiles.remove(payloadId) ?: return@withLock
        outgoing.tempFile.delete()
        _activeTransfers.value = _activeTransfers.value.filterNot { it.payloadId == payloadId }
        if (!succeeded) {
            database.withTransaction {
                val pending = dao.getPendingPacket(outgoing.messageId) ?: return@withTransaction
                advanceMessageStatus(outgoing.messageId, MessageDeliveryStatus.FAILED)
                dao.enqueuePendingPacket(pending.copy(nextRetryAt = Long.MAX_VALUE))
            }
            _errors.tryEmit("File transfer interrupted or canceled")
        }
    }

    suspend fun sendTyping(peerDeviceId: String, typing: Boolean) {
        val prof = profileFlow.first()
        val ep = deviceToEndpointId[peerDeviceId] ?: dao.getPeer(peerDeviceId)?.endpointId ?: return
        if (!connectedEndpoints.contains(ep)) return
        val wire = WirePacket(
            type = PacketType.TYPING,
            packetId = UUID.randomUUID().toString(),
            originId = prof.deviceId,
            originName = effectiveName(prof),
            targetId = peerDeviceId,
            ttl = 1,
            hopCount = 0,
            trail = listOf(prof.deviceId),
            timestampMs = System.currentTimeMillis(),
            payloadJson = JSONObject().put("typing", typing).toString()
        )
        runCatching { transport.sendBytes(ep, wire.toJsonBytes()) }
    }

    suspend fun markConversationRead(convId: String) {
        dao.markConversationRead(convId)
        val prof = profileFlow.first()
        if (convId.startsWith("room:") || prof.deviceId.isBlank()) return
        val unread = dao.getUnreadIncomingMessages(convId, prof.deviceId)
        if (unread.isEmpty()) return
        val ep = deviceToEndpointId[convId] ?: dao.getPeer(convId)?.endpointId ?: return
        val peer = dao.getPeer(convId) ?: return
        if (peer.blocked) return
        val pubB64 = peer.publicKeyB64 ?: return
        val aesKey = deriveAesKeyForPeer(prof.deviceId, peer.deviceId, pubB64) ?: return

        for (batch in unread.chunked(100)) {
            val ackPacketId = UUID.randomUUID().toString()
            val ackSeq = nextOutgoingAckSeq(prof.deviceId, peer.deviceId)
            val canonicalConvId = canonicalConversationId(prof.deviceId, peer.deviceId)
            val authPayload = buildAuthenticatedAckPayload(
                crypto = crypto,
                aesKey = aesKey,
                ackType = AckType.READ,
                senderId = prof.deviceId,
                recipientId = peer.deviceId,
                conversationId = canonicalConvId,
                packetId = ackPacketId,
                ackSeq = ackSeq,
                messageIds = batch.map { it.id }
            )
            val wire = WirePacket(
                type = PacketType.ACK_READ,
                packetId = ackPacketId,
                originId = prof.deviceId,
                originName = effectiveName(prof),
                targetId = convId,
                ttl = MeshRouter.MAX_TTL,
                hopCount = 0,
                trail = listOf(prof.deviceId),
                timestampMs = System.currentTimeMillis(),
                payloadJson = authPayload
            )
            if (runCatching { transport.sendBytes(ep, wire.toJsonBytes()) }.isSuccess) {
                database.withTransaction {
                    for (message in batch) advanceMessageStatus(message.id, MessageDeliveryStatus.READ)
                }
            }
        }
    }

    suspend fun createOrJoinRoom(name: String, password: String?): String {
        val prof = profileFlow.first()
        val cleanTitle = name.trim()
        val roomId = "room:${crypto.sha256Hex(cleanTitle.lowercase()).take(12)}"
        val existing = dao.getConversation(roomId)
        val roomKeyB64 = existing?.roomKeyB64 ?: crypto.encodeKeyB64(crypto.generateRandomRoomKey())
        val hash = password?.takeIf { it.isNotBlank() }?.let { crypto.sha256Hex(it.trim()) }

        dao.upsertConversation(
            ConversationEntity(
                id = roomId,
                isRoom = true,
                title = cleanTitle,
                peerDeviceId = null,
                roomPasswordHash = hash ?: existing?.roomPasswordHash,
                roomKeyB64 = roomKeyB64,
                pendingRoomKeyB64 = null,
                roomLocked = false,
                pinned = existing?.pinned ?: false,
                muted = existing?.muted ?: false,
                unreadCount = 0,
                lastMessageText = "Encrypted Nearby Room (256-bit key)",
                lastMessageAt = System.currentTimeMillis()
            )
        )

        val wire = WirePacket(
            type = PacketType.ROOM_ANNOUNCE,
            packetId = UUID.randomUUID().toString(),
            originId = prof.deviceId,
            originName = effectiveName(prof),
            targetId = "ALL",
            ttl = MeshRouter.MAX_TTL,
            hopCount = 0,
            trail = listOf(prof.deviceId),
            timestampMs = System.currentTimeMillis(),
            payloadJson = JSONObject().apply {
                put("roomId", roomId)
                put("title", cleanTitle)
                if (hash != null) put("passwordHash", hash)
            }.toString()
        )
        broadcastToConnectedEndpoints(wire.toJsonBytes())
        shareRoomKeyWithConnectedPeers(roomId, cleanTitle, roomKeyB64, hash, prof)
        return roomId
    }

    private suspend fun shareRoomKeyWithConnectedPeers(
        roomId: String,
        title: String,
        roomKeyB64: String,
        passwordHash: String?,
        prof: UserProfilePrefs
    ) {
        val myKeys = crypto.getOrCreateIdentity()
        for (ep in connectedEndpoints) {
            val devId = endpointToDeviceId[ep] ?: continue
            val peer = dao.getPeer(devId) ?: continue
            val pubB64 = peer.publicKeyB64 ?: continue
            runCatching {
                val aesKey = crypto.derivePeerAesKey(
                    myPrivateKey = myKeys.privateKey,
                    peerPublicKey = crypto.decodeKeyB64(pubB64),
                    myDeviceId = prof.deviceId,
                    peerDeviceId = peer.deviceId
                )
                val inner = JSONObject().apply {
                    put("roomId", roomId)
                    put("title", title)
                    put("roomKeyB64", roomKeyB64)
                    if (passwordHash != null) put("passwordHash", passwordHash)
                }.toString()
                val seq = System.currentTimeMillis()
                val box = crypto.encrypt(aesKey, inner.toByteArray(Charsets.UTF_8), prof.deviceId, peer.deviceId, seq)
                val sharePacket = WirePacket(
                    type = PacketType.ROOM_KEY_SHARE,
                    packetId = UUID.randomUUID().toString(),
                    originId = prof.deviceId,
                    originName = effectiveName(prof),
                    targetId = peer.deviceId,
                    ttl = 1,
                    hopCount = 0,
                    trail = listOf(prof.deviceId),
                    timestampMs = System.currentTimeMillis(),
                    payloadJson = JSONObject().apply {
                        put("ciphertextB64", box.ciphertextB64)
                        put("seqNumber", box.seqNumber)
                    }.toString()
                )
                transport.sendBytes(ep, sharePacket.toJsonBytes())
            }
        }
    }

    suspend fun sendSosBroadcast(note: String): Boolean = sendSos(
        text = "SOS EMERGENCY: ${note.ifBlank { "Immediate assistance needed nearby" }}",
        msgId = UUID.randomUUID().toString()
    )

    private suspend fun sendSos(text: String, msgId: String): Boolean {
        val prof = profileFlow.first()
        val now = System.currentTimeMillis()
        val wire = WirePacket(
            type = PacketType.SOS_BROADCAST,
            packetId = msgId,
            originId = prof.deviceId,
            originName = effectiveName(prof),
            targetId = EVERYONE_ROOM_ID,
            ttl = MeshRouter.MAX_TTL,
            hopCount = 0,
            trail = listOf(prof.deviceId),
            timestampMs = now,
            payloadJson = JSONObject().put("text", text).toString()
        )
        meshRouter.markAndCheckDuplicate(msgId)
        val sent = broadcastToConnectedEndpoints(wire.toJsonBytes())
        dao.insertMessage(
            MessageEntity(
                id = msgId,
                conversationId = EVERYONE_ROOM_ID,
                senderId = prof.deviceId,
                senderName = effectiveName(prof),
                recipientId = EVERYONE_ROOM_ID,
                kind = "sos",
                text = text,
                attachmentPath = null,
                attachmentName = null,
                replyToId = null,
                replyToSnippet = null,
                forwardedFrom = null,
                timestamp = now,
                status = if (sent) MessageDeliveryStatus.SENT else MessageDeliveryStatus.FAILED,
                isRelayed = false,
                hopCount = 0,
                encrypted = false,
                seqNumber = now,
                expiresAt = null
            )
        )
        return sent
    }

    suspend fun sendCallSignal(targetDeviceId: String, signalJson: String): Boolean {
        val prof = profileFlow.first()
        val peer = dao.getPeer(targetDeviceId) ?: return false
        val ep = peer.endpointId ?: return false
        if (peer.blocked) return false
        val publicKey = peer.publicKeyB64 ?: return false
        val key = deriveAesKeyForPeer(prof.deviceId, targetDeviceId, publicKey) ?: return false
        val packetId = UUID.randomUUID().toString()
        val aad = "CALL_SIGNAL|${prof.deviceId}|$targetDeviceId|$packetId".toByteArray(Charsets.UTF_8)
        val ciphertext = crypto.encryptBytes(key, signalJson.toByteArray(Charsets.UTF_8), aad)
        if (!connectedEndpoints.contains(ep)) return false
        val wire = WirePacket(
            type = PacketType.CALL_SIGNAL,
            packetId = packetId,
            originId = prof.deviceId,
            originName = effectiveName(prof),
            targetId = targetDeviceId,
            ttl = 1,
            hopCount = 0,
            trail = listOf(prof.deviceId),
            timestampMs = System.currentTimeMillis(),
            payloadJson = JSONObject().put("ciphertextB64", Base64.getEncoder().encodeToString(ciphertext)).toString()
        )
        return runCatching {
            transport.sendBytes(ep, wire.toJsonBytes())
            true
        }.getOrDefault(false)
    }

    suspend fun logCall(record: CallLogEntity) = dao.insertCall(record)

    suspend fun deleteMessage(msgId: String) = dao.deleteMessage(msgId)
    suspend fun togglePin(conv: ConversationEntity) = dao.upsertConversation(conv.copy(pinned = !conv.pinned))
    suspend fun toggleMute(conv: ConversationEntity) = dao.upsertConversation(conv.copy(muted = !conv.muted))
    suspend fun clearConversationMessages(convId: String) = dao.deleteMessagesForConversation(convId)
    suspend fun toggleBlockPeer(peer: PeerEntity) = dao.upsertPeer(peer.copy(blocked = !peer.blocked))

    suspend fun exportChatsToTxt(): File {
        val msgs = dao.getAllMessagesOnce()
        val outFile = File(context.cacheDir, "nearchat_export_${System.currentTimeMillis()}.txt")
        val content = msgs.joinToString("\n") { m ->
            "[${java.util.Date(m.timestamp)}] ${m.senderName} -> ${m.recipientId}: ${m.text}"
        }.ifBlank { "No messages stored locally." }
        outFile.writeText(content)
        return outFile
    }

    suspend fun wipeAllLocalData() {
        stopNearbyRadio()
        crypto.clearStoredIdentity()
        crypto.rotateIdentity()
        dao.clearMessages()
        dao.clearConversations()
        dao.clearPeers()
        dao.clearPendingPackets()
        dao.clearAckStates()
        dao.clearCalls()
        dao.clearMeshLogs()
        roomReplayWindows.clear()
        roomShareReplayWindows.clear()
        roomOutgoingSeq.clear()
        pendingIncomingMeta.clear()
        pendingUnmatchedFiles.values.forEach { it.second.delete() }
        pendingUnmatchedFiles.clear()
        pendingOutgoingFiles.values.forEach { it.tempFile.delete() }
        pendingOutgoingFiles.clear()
        runCatching { File(context.filesDir, "received").deleteRecursively() }
        runCatching { File(context.filesDir, "outgoing").deleteRecursively() }
        cleanupOrphanedTempFiles()
        dataStore.edit { it.clear() }
        ensureEveryoneRoom()
    }

    private fun collectTransportEvents() {
        scope.launch {
            transport.events.collect { ev ->
                when (ev) {
                    is TransportEvent.EndpointFound -> handleEndpointFound(ev)
                    is TransportEvent.EndpointLost -> handleEndpointLost(ev.endpointId)
                    is TransportEvent.ConnectionRequested -> handleConnectionRequested(ev)
                    is TransportEvent.Connected -> handleConnected(ev.endpointId)
                    is TransportEvent.Disconnected -> handleDisconnected(ev.endpointId)
                    is TransportEvent.BytesReceived -> handleBytesReceived(ev.endpointId, ev.bytes)
                    is TransportEvent.FileProgress -> {
                        _activeTransfers.value = _activeTransfers.value.map {
                            if (it.payloadId == ev.payloadId) it.copy(progress = ev.progress) else it
                        }
                    }
                    is TransportEvent.FileFinished -> finishOutgoingFile(ev.payloadId, ev.succeeded)
                    is TransportEvent.FileReceived -> handleFileReceived(ev.endpointId, ev.payloadId, ev.file)
                    is TransportEvent.Error -> _errors.tryEmit(ev.message)
                    is TransportEvent.StreamReceived -> Unit
                }
            }
        }
    }

    private suspend fun handleEndpointFound(ev: TransportEvent.EndpointFound) {
        val ep = ev.endpoint
        endpointToDeviceId[ep.endpointId] = ep.deviceId
        deviceToEndpointId[ep.deviceId] = ep.endpointId
        val existing = dao.getPeer(ep.deviceId)
        if (existing?.blocked == true) return
        val updated = (existing ?: PeerEntity(
            deviceId = ep.deviceId,
            endpointId = ep.endpointId,
            displayName = ep.displayName,
            avatarColorHex = 0xFF0369A1L,
            publicKeyB64 = null,
            safetyFingerprint = null,
            trusted = false,
            identityVerified = false,
            blocked = false,
            connected = false,
            outOfRange = false,
            isRelayed = false,
            hopCount = 0,
            isTyping = false,
            lastSeenAt = System.currentTimeMillis()
        )).copy(
            endpointId = ep.endpointId,
            displayName = ep.displayName,
            outOfRange = false,
            lastSeenAt = System.currentTimeMillis()
        )
        dao.upsertPeer(updated)

        val prof = profileFlow.first()
        if (updated.trusted && prof.autoConnectTrusted && !updated.connected) {
            try {
                transport.requestConnection(ep.endpointId, "${prof.deviceId}|${effectiveName(prof)}")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _errors.tryEmit("Nearby reconnection failed: ${error.message}")
            }
        }
    }

    private suspend fun handleEndpointLost(endpointId: String) {
        val devId = endpointToDeviceId[endpointId] ?: return
        val peer = dao.getPeer(devId) ?: return
        if (!peer.connected) {
            dao.upsertPeer(peer.copy(outOfRange = true))
        }
    }

    private suspend fun handleConnectionRequested(ev: TransportEvent.ConnectionRequested) {
        val parts = ev.endpointName.split("|", limit = 2)
        val devId = parts.getOrNull(0) ?: ev.endpointId
        val name = parts.getOrNull(1) ?: ev.endpointName
        endpointToDeviceId[ev.endpointId] = devId
        deviceToEndpointId[devId] = ev.endpointId

        val existing = dao.getPeer(devId)
        if (existing?.blocked == true) {
            transport.rejectConnection(ev.endpointId)
            return
        }
        val prof = profileFlow.first()
        if (existing?.trusted == true && prof.autoConnectTrusted) {
            transport.acceptConnection(ev.endpointId)
        } else {
            _pendingAuthDialog.value = PendingAuthDialog(ev.endpointId, devId, name, ev.authDigits)
        }
    }

    private suspend fun handleConnected(endpointId: String) {
        connectedEndpoints.add(endpointId)
        val prof = profileFlow.first()
        val myKeys = crypto.getOrCreateIdentity()
        val p2pMac = WifiDirectFallbackTransport.normalizeValidMac(wifiDirect.state.value.thisDeviceAddress)
        val hello = WirePacket(
            type = PacketType.HELLO_KEY_EXCHANGE,
            packetId = UUID.randomUUID().toString(),
            originId = prof.deviceId,
            originName = effectiveName(prof),
            targetId = "ALL",
            ttl = 1,
            hopCount = 0,
            trail = listOf(prof.deviceId),
            timestampMs = System.currentTimeMillis(),
            payloadJson = JSONObject().apply {
                put("publicKeyB64", crypto.encodeKeyB64(myKeys.publicKey))
                if (p2pMac != null) put("wifiP2pMac", p2pMac)
            }.toString()
        )
        runCatching { transport.sendBytes(endpointId, hello.toJsonBytes()) }

        val selfAnnounce = buildKeyAnnouncePacket(prof, myKeys.publicKey)
        meshRouter.markAndCheckDuplicate(selfAnnounce.packetId)
        runCatching { transport.sendBytes(endpointId, selfAnnounce.toJsonBytes()) }

        for (knownPeer in dao.getKnownKeyPeers()) {
            val pub = knownPeer.publicKeyB64 ?: continue
            val pkt = WirePacket(
                type = PacketType.MESH_KEY_ANNOUNCE,
                packetId = UUID.randomUUID().toString(),
                originId = knownPeer.deviceId,
                originName = knownPeer.displayName,
                targetId = "ALL",
                ttl = MeshRouter.MAX_TTL - 1,
                hopCount = 1,
                trail = listOf(knownPeer.deviceId, prof.deviceId),
                timestampMs = System.currentTimeMillis(),
                payloadJson = JSONObject().put("publicKeyB64", pub).toString()
            )
            runCatching { transport.sendBytes(endpointId, pkt.toJsonBytes()) }
        }
    }

    private fun buildKeyAnnouncePacket(prof: UserProfilePrefs, pubKey: ByteArray): WirePacket =
        WirePacket(
            type = PacketType.MESH_KEY_ANNOUNCE,
            packetId = UUID.randomUUID().toString(),
            originId = prof.deviceId,
            originName = effectiveName(prof),
            targetId = "ALL",
            ttl = MeshRouter.MAX_TTL,
            hopCount = 0,
            trail = listOf(prof.deviceId),
            timestampMs = System.currentTimeMillis(),
            payloadJson = JSONObject().put("publicKeyB64", crypto.encodeKeyB64(pubKey)).toString()
        )

    private suspend fun handleDisconnected(endpointId: String) {
        connectedEndpoints.remove(endpointId)
        val devId = endpointToDeviceId[endpointId] ?: return
        deviceToEndpointId.remove(devId, endpointId)
        val peer = dao.getPeer(devId) ?: return
        dao.upsertPeer(peer.copy(connected = false, outOfRange = true, isTyping = false))
    }

    private fun isVoiceFrameBytes(bytes: ByteArray): Boolean {
        if (bytes.size <= VoiceCallEngine.HEADER_BYTES) return false
        for (i in 0 until 4) {
            if (bytes[i] != VoiceCallEngine.MAGIC_VOICE_HEADER[i]) return false
        }
        return true
    }

    private suspend fun handleBytesReceived(endpointId: String, bytes: ByteArray) {
        if (isVoiceFrameBytes(bytes)) {
            _incomingVoiceFrames.tryEmit(bytes)
            return
        }

        val packet = WirePacket.fromJsonBytes(bytes) ?: return
        if (packet.packetId.isBlank() || packet.originId.isBlank()) return
        val prof = profileFlow.first()
        if (packet.originId == prof.deviceId) return

        if (packet.type != PacketType.TYPING && packet.type != PacketType.HELLO_KEY_EXCHANGE &&
            packet.type != PacketType.FILE_META &&
            meshRouter.markAndCheckDuplicate(packet.packetId)
        ) {
            if (packet.targetId == prof.deviceId) {
                when (packet.type) {
                    PacketType.CHAT_MESSAGE -> handleDuplicateDirectChatPacket(endpointId, packet, prof)
                }
            }
            return
        }

        meshRouter.recordRoute(packet.originId, endpointId, packet.hopCount, packet.ttl)
        _meshRoutes.value = meshRouter.getRoutes()

        when (packet.type) {
            PacketType.HELLO_KEY_EXCHANGE -> {
                if (endpointId !in connectedEndpoints) return
                val advertisedId = endpointToDeviceId[endpointId]
                if (advertisedId != null && advertisedId != packet.originId) return
                val obj = runCatching { JSONObject(packet.payloadJson) }.getOrNull() ?: return
                val pubB64 = obj.optString("publicKeyB64")
                val p2pMac = WifiDirectFallbackTransport.normalizeValidMac(obj.optString("wifiP2pMac"))
                if (pubB64.isNotBlank()) {
                    upsertPeerPublicKey(
                        deviceId = packet.originId,
                        displayName = packet.originName,
                        endpointId = endpointId,
                        pubB64 = pubB64,
                        wifiP2pMac = p2pMac,
                        isDirect = true,
                        hopCount = 0
                    )
                    val peer = dao.getPeer(packet.originId)
                    if (peer?.publicKeyB64 == pubB64 && peer.endpointId == endpointId && !peer.blocked) {
                        endpointToDeviceId[endpointId] = packet.originId
                        deviceToEndpointId[packet.originId] = endpointId
                        flushPendingPacketsFor(packet.originId)
                    }
                }
            }

            PacketType.MESH_KEY_ANNOUNCE -> {
                val obj = runCatching { JSONObject(packet.payloadJson) }.getOrNull() ?: return
                val pubB64 = obj.optString("publicKeyB64")
                if (pubB64.isNotBlank()) {
                    upsertPeerPublicKey(
                        deviceId = packet.originId,
                        displayName = packet.originName,
                        endpointId = endpointId,
                        pubB64 = pubB64,
                        wifiP2pMac = null,
                        isDirect = false,
                        hopCount = packet.hopCount
                    )
                }
                relayPacketIfAllowed(endpointId, packet, prof.deviceId)
            }

            PacketType.ROOM_KEY_SHARE -> {
                if (packet.targetId == prof.deviceId) {
                    handleIncomingRoomKeyShare(packet, prof)
                }
            }

            PacketType.CHAT_MESSAGE -> handleIncomingChatPacket(endpointId, packet, prof)

            PacketType.ACK_DELIVERED -> {
                if (packet.targetId == prof.deviceId) {
                    handleAuthenticatedAckPacket(packet, prof, AckType.DELIVERED)
                } else {
                    relayPacketIfAllowed(endpointId, packet, prof.deviceId)
                }
            }

            PacketType.ACK_READ -> {
                if (packet.targetId == prof.deviceId) {
                    handleAuthenticatedAckPacket(packet, prof, AckType.READ)
                } else {
                    relayPacketIfAllowed(endpointId, packet, prof.deviceId)
                }
            }

            PacketType.TYPING -> {
                val typing = runCatching { JSONObject(packet.payloadJson).optBoolean("typing", false) }.getOrDefault(false)
                dao.getPeer(packet.originId)?.let { dao.upsertPeer(it.copy(isTyping = typing)) }
            }

            PacketType.FILE_META -> {
                if (packet.targetId != prof.deviceId) return
                val peer = dao.getPeer(packet.originId) ?: return
                if (peer.blocked) return
                val pubB64 = peer.publicKeyB64 ?: return
                val aesKey = deriveAesKeyForPeer(prof.deviceId, peer.deviceId, pubB64) ?: return

                val parsed = parseEncryptedFileMetaJson(
                    crypto = crypto,
                    aesKey = aesKey,
                    senderId = packet.originId,
                    senderName = packet.originName,
                    recipientId = prof.deviceId,
                    payloadJson = packet.payloadJson,
                    timestampMs = packet.timestampMs,
                    metaMessageId = packet.packetId
                )
                if (parsed == null) {
                    _errors.tryEmit("Rejected invalid or unauthenticated file metadata from ${packet.originName}")
                    return
                }
                val (pid, meta) = parsed
                if (peer.endpointId != endpointId || meta.conversationId != prof.deviceId) return
                val payloadKey = endpointId to pid
                val existingMsg = dao.getMessage(packet.packetId)
                if (existingMsg != null && existingMsg.senderId == peer.deviceId && existingMsg.recipientId == prof.deviceId) {
                    sendDeliveredAck(endpointId, prof, packet.originId, packet.packetId)
                    return
                }
                val alreadyReceived = pendingUnmatchedFiles.remove(payloadKey)?.second
                if (alreadyReceived != null) {
                    finalizeReceivedFile(endpointId, packet.packetId, meta, alreadyReceived, prof)
                } else {
                    pendingIncomingMeta[payloadKey] = meta
                }
            }

            PacketType.ROOM_ANNOUNCE -> {
                val obj = runCatching { JSONObject(packet.payloadJson) }.getOrNull() ?: return
                val rId = obj.optString("roomId")
                val title = obj.optString("title")
                val hash = obj.optString("passwordHash").takeIf { it.isNotBlank() }
                if (rId.isNotBlank() && dao.getConversation(rId) == null) {
                    dao.upsertConversation(
                        ConversationEntity(
                            id = rId,
                            isRoom = true,
                            title = title,
                            peerDeviceId = null,
                            roomPasswordHash = hash,
                            roomKeyB64 = null,
                            pendingRoomKeyB64 = null,
                            roomLocked = hash != null,
                            pinned = false,
                            muted = false,
                            unreadCount = 0,
                            lastMessageText = if (hash != null) "Locked private room announced by ${packet.originName}" else "Room announced by ${packet.originName}",
                            lastMessageAt = System.currentTimeMillis()
                        )
                    )
                }
                relayPacketIfAllowed(endpointId, packet, prof.deviceId)
            }

            PacketType.SOS_BROADCAST -> {
                val text = runCatching { JSONObject(packet.payloadJson).optString("text") }.getOrDefault("")
                if (text.isNotBlank()) {
                    dao.insertMessage(
                        MessageEntity(
                            id = packet.packetId,
                            conversationId = EVERYONE_ROOM_ID,
                            senderId = packet.originId,
                            senderName = packet.originName,
                            recipientId = EVERYONE_ROOM_ID,
                            kind = "sos",
                            text = text,
                            attachmentPath = null,
                            attachmentName = null,
                            replyToId = null,
                            replyToSnippet = null,
                            forwardedFrom = null,
                            timestamp = packet.timestampMs,
                            status = MessageDeliveryStatus.DELIVERED,
                            isRelayed = packet.hopCount > 0,
                            hopCount = packet.hopCount,
                            encrypted = false,
                            seqNumber = packet.timestampMs,
                            expiresAt = null
                        )
                    )
                }
                relayPacketIfAllowed(endpointId, packet, prof.deviceId)
            }

            PacketType.CALL_SIGNAL -> {
                if (packet.targetId != prof.deviceId) return
                val peer = dao.getPeer(packet.originId) ?: return
                if (peer.blocked || peer.endpointId != endpointId || endpointId !in connectedEndpoints) return
                val publicKey = peer.publicKeyB64 ?: return
                val key = deriveAesKeyForPeer(prof.deviceId, peer.deviceId, publicKey) ?: return
                val aad = "CALL_SIGNAL|${peer.deviceId}|${prof.deviceId}|${packet.packetId}".toByteArray(Charsets.UTF_8)
                val signal = runCatching {
                    val ciphertext = JSONObject(packet.payloadJson).getString("ciphertextB64")
                    crypto.decryptBytes(key, Base64.getDecoder().decode(ciphertext), aad).toString(Charsets.UTF_8)
                }.getOrNull() ?: return
                _callSignals.tryEmit(IncomingCallSignal(peer.deviceId, peer.displayName, endpointId, signal))
            }
        }
    }

    private suspend fun upsertPeerPublicKey(
        deviceId: String,
        displayName: String,
        endpointId: String,
        pubB64: String,
        wifiP2pMac: String?,
        isDirect: Boolean,
        hopCount: Int
    ) {
        val myKeys = crypto.getOrCreateIdentity()
        val decoded = runCatching { crypto.decodeKeyB64(pubB64) }.getOrNull() ?: return
        if (decoded.size != 32) return
        val fp = crypto.computeSafetyFingerprint(myKeys.publicKey, decoded)
        val prev = dao.getPeer(deviceId)
        if (prev?.blocked == true) return

        val keyChanged = prev?.publicKeyB64 != null && prev.publicKeyB64 != pubB64
        if (keyChanged && (!isDirect || prev?.trusted == true || prev?.identityVerified == true)) {
            _errors.tryEmit("Rejected a different identity key for $displayName")
            if (isDirect) runCatching { transport.disconnectFromEndpoint(endpointId) }
            return
        }
        if (keyChanged) {
            _errors.tryEmit("SECURITY WARNING: $displayName's identity key changed! Re-verify Safety Fingerprint before trusting.")
        }

        val nextTrusted = when {
            keyChanged -> false
            prev != null -> prev.trusted
            else -> false
        }
        val nextVerified = if (keyChanged) false else (prev?.identityVerified ?: false)
        val cleanMac = WifiDirectFallbackTransport.normalizeValidMac(wifiP2pMac)
            ?: WifiDirectFallbackTransport.normalizeValidMac(prev?.wifiP2pMac)

        val peer = (prev ?: PeerEntity(
            deviceId = deviceId,
            endpointId = if (isDirect) endpointId else null,
            displayName = displayName,
            avatarColorHex = 0xFF0369A1L,
            publicKeyB64 = pubB64,
            safetyFingerprint = fp,
            trusted = false,
            identityVerified = false,
            blocked = false,
            connected = isDirect,
            outOfRange = !isDirect,
            isRelayed = !isDirect,
            hopCount = hopCount,
            isTyping = false,
            lastSeenAt = System.currentTimeMillis(),
            wifiP2pMac = cleanMac
        )).copy(
            endpointId = if (isDirect) endpointId else prev?.endpointId,
            displayName = displayName,
            publicKeyB64 = pubB64,
            safetyFingerprint = fp,
            trusted = nextTrusted,
            identityVerified = nextVerified,
            connected = if (isDirect) true else (prev?.connected ?: false),
            outOfRange = if (isDirect) false else (prev?.outOfRange ?: true),
            isRelayed = !isDirect && prev?.connected != true,
            hopCount = if (isDirect || prev?.connected == true) 0 else hopCount,
            lastIncomingSeq = if (keyChanged) 0L else (prev?.lastIncomingSeq ?: 0L),
            replayWindowMask = if (keyChanged) 0L else (prev?.replayWindowMask ?: 0L),
            wifiP2pMac = cleanMac,
            lastSeenAt = System.currentTimeMillis()
        )
        dao.upsertPeer(peer)
        if (dao.getConversation(peer.deviceId) == null) {
            dao.upsertConversation(
                ConversationEntity(
                    id = peer.deviceId,
                    isRoom = false,
                    title = peer.displayName,
                    peerDeviceId = peer.deviceId,
                    roomPasswordHash = null,
                    roomKeyB64 = null,
                    pinned = false,
                    muted = false,
                    unreadCount = 0,
                    lastMessageText = if (isDirect) "X25519 + AES-256-GCM encrypted chat (Unverified)" else "Reachable via mesh ($hopCount hops)",
                    lastMessageAt = System.currentTimeMillis()
                )
            )
        }
    }

    private suspend fun handleIncomingRoomKeyShare(packet: WirePacket, prof: UserProfilePrefs) {
        val peer = dao.getPeer(packet.originId) ?: return
        if (peer.blocked) return
        val pubB64 = peer.publicKeyB64 ?: return
        val obj = runCatching { JSONObject(packet.payloadJson) }.getOrNull() ?: return
        val ciphertextB64 = obj.optString("ciphertextB64")
        val seq = obj.optLong("seqNumber", 0L)
        val curReplay = roomShareReplayWindows[peer.deviceId] ?: (0L to 0L)
        val replayCheck = CryptoEngine.evaluateReplayWindow(seq, curReplay.first, curReplay.second)
        if (!replayCheck.accepted) return

        runCatching {
            val myKeys = crypto.getOrCreateIdentity()
            val aesKey = crypto.derivePeerAesKey(
                myPrivateKey = myKeys.privateKey,
                peerPublicKey = crypto.decodeKeyB64(pubB64),
                myDeviceId = prof.deviceId,
                peerDeviceId = peer.deviceId
            )
            val plain = crypto.decrypt(aesKey, EncryptedPayloadBox(ciphertextB64, seq), peer.deviceId, prof.deviceId)
            roomShareReplayWindows[peer.deviceId] = replayCheck.newHighestSeq to replayCheck.newWindowMask
            val inner = JSONObject(String(plain, Charsets.UTF_8))
            val roomId = inner.optString("roomId")
            val title = inner.optString("title")
            val roomKeyB64 = inner.optString("roomKeyB64")
            val hash = inner.optString("passwordHash").takeIf { it.isNotBlank() }
            if (roomId.isNotBlank() && roomKeyB64.isNotBlank()) {
                val existing = dao.getConversation(roomId)
                val alreadyUnlocked = existing != null && !existing.roomLocked && existing.roomKeyB64 != null
                val requiresPassword = hash != null && !alreadyUnlocked
                dao.upsertConversation(
                    ConversationEntity(
                        id = roomId,
                        isRoom = true,
                        title = existing?.title ?: title,
                        peerDeviceId = null,
                        roomPasswordHash = hash ?: existing?.roomPasswordHash,
                        roomKeyB64 = if (requiresPassword) existing?.roomKeyB64 else roomKeyB64,
                        pendingRoomKeyB64 = if (requiresPassword) roomKeyB64 else null,
                        roomLocked = requiresPassword,
                        pinned = existing?.pinned ?: false,
                        muted = existing?.muted ?: false,
                        unreadCount = existing?.unreadCount ?: 0,
                        lastMessageText = if (requiresPassword) "Password required to unlock room" else (existing?.lastMessageText ?: "Encrypted room key received"),
                        lastMessageAt = existing?.lastMessageAt ?: System.currentTimeMillis()
                    )
                )
            }
        }
    }

    private suspend fun resolveRoomAesKey(roomId: String): ByteArray? {
        if (roomId == EVERYONE_ROOM_ID) {
            return crypto.derivePublicChannelKey(EVERYONE_ROOM_ID)
        }
        val conv = dao.getConversation(roomId) ?: return null
        if (conv.roomLocked) return null
        val keyB64 = conv.roomKeyB64 ?: return null
        return runCatching { crypto.decodeKeyB64(keyB64) }.getOrNull()
    }

    private suspend fun handleIncomingChatPacket(
        endpointId: String,
        packet: WirePacket,
        prof: UserProfilePrefs
    ) {
        val isForMe = packet.targetId == prof.deviceId
        val isRoom = packet.targetId.startsWith("room:")

        if (isForMe || isRoom) {
            if (packet.targetId == EVERYONE_ROOM_ID) {
                val now = System.currentTimeMillis()
                val recent = everyoneRateLimiter.getOrPut(packet.originId) { mutableListOf() }
                recent.removeAll { now - it > 10_000L }
                if (recent.size >= 5) return
                recent.add(now)
            }

            val obj = runCatching { JSONObject(packet.payloadJson) }.getOrNull() ?: return
            val ciphertextB64 = obj.optString("ciphertextB64")
            val seq = obj.optLong("seqNumber", 0L)

            val decryptedBytes: ByteArray = try {
                if (isForMe) {
                    val peer = dao.getPeer(packet.originId) ?: return
                    if (peer.blocked) return
                    val pubB64 = peer.publicKeyB64 ?: return
                    val aesKey = deriveAesKeyForPeer(prof.deviceId, peer.deviceId, pubB64) ?: return
                    val replayCheck = CryptoEngine.evaluateReplayWindow(seq, peer.lastIncomingSeq, peer.replayWindowMask)
                    if (!replayCheck.accepted) {
                        // Post-restart or lost-ACK retry: if already stored & decrypts cleanly, re-send ACK_DELIVERED
                        val existing = dao.getMessage(packet.packetId)
                        if (existing != null &&
                            existing.senderId == peer.deviceId &&
                            existing.recipientId == prof.deviceId &&
                            existing.seqNumber == seq
                        ) {
                            runCatching {
                                crypto.decrypt(aesKey, EncryptedPayloadBox(ciphertextB64, seq), peer.deviceId, prof.deviceId)
                            }.onSuccess {
                                sendDeliveredAck(endpointId, prof, packet.originId, packet.packetId)
                            }
                        }
                        return
                    }
                    val plain = crypto.decrypt(aesKey, EncryptedPayloadBox(ciphertextB64, seq), peer.deviceId, prof.deviceId)
                    dao.upsertPeer(
                        peer.copy(
                            lastIncomingSeq = replayCheck.newHighestSeq,
                            replayWindowMask = replayCheck.newWindowMask,
                            lastSeenAt = System.currentTimeMillis()
                        )
                    )
                    plain
                } else {
                    val roomKey = resolveRoomAesKey(packet.targetId) ?: return
                    val replayKey = "${packet.targetId}|${packet.originId}"
                    val curState = roomReplayWindows[replayKey] ?: (0L to 0L)
                    val replayCheck = CryptoEngine.evaluateReplayWindow(seq, curState.first, curState.second)
                    if (!replayCheck.accepted) {
                        return
                    }
                    val plain = crypto.decrypt(roomKey, EncryptedPayloadBox(ciphertextB64, seq), packet.originId, packet.targetId)
                    roomReplayWindows[replayKey] = replayCheck.newHighestSeq to replayCheck.newWindowMask
                    plain
                }
            } catch (e: Exception) {
                _errors.tryEmit("Decryption failed for packet from ${packet.originName}: ${e.message}")
                return
            }

            val inner = JSONObject(String(decryptedBytes, Charsets.UTF_8))
            val convId = if (isForMe) packet.originId else packet.targetId
            val text = inner.optString("text")
            val msg = MessageEntity(
                id = packet.packetId,
                conversationId = convId,
                senderId = packet.originId,
                senderName = packet.originName,
                recipientId = packet.targetId,
                kind = inner.optString("kind", "text"),
                text = text,
                attachmentPath = null,
                attachmentName = null,
                replyToId = inner.optString("replyToId").takeIf { it.isNotBlank() },
                replyToSnippet = inner.optString("replyToSnippet").takeIf { it.isNotBlank() },
                forwardedFrom = inner.optString("forwardedFrom").takeIf { it.isNotBlank() },
                timestamp = packet.timestampMs,
                status = MessageDeliveryStatus.DELIVERED,
                isRelayed = packet.hopCount > 0,
                hopCount = packet.hopCount,
                encrypted = packet.targetId != EVERYONE_ROOM_ID,
                seqNumber = seq,
                expiresAt = inner.optLong("expiresAt", -1L).takeIf { it > 0L }
            )
            dao.insertMessage(msg)

            val prevConv = dao.getConversation(convId)
            dao.upsertConversation(
                ConversationEntity(
                    id = convId,
                    isRoom = isRoom,
                    title = prevConv?.title ?: packet.originName,
                    peerDeviceId = if (isForMe) packet.originId else null,
                    roomPasswordHash = prevConv?.roomPasswordHash,
                    roomKeyB64 = prevConv?.roomKeyB64,
                    pendingRoomKeyB64 = prevConv?.pendingRoomKeyB64,
                    roomLocked = prevConv?.roomLocked ?: false,
                    pinned = prevConv?.pinned ?: false,
                    muted = prevConv?.muted ?: false,
                    unreadCount = (prevConv?.unreadCount ?: 0) + 1,
                    lastMessageText = text,
                    lastMessageAt = packet.timestampMs,
                    lastMessageStatus = MessageDeliveryStatus.DELIVERED
                )
            )

            dao.insertMeshLog(
                MeshLogEntity(
                    packetId = packet.packetId,
                    fromDevice = packet.originName,
                    toDevice = effectiveName(prof),
                    action = "DELIVERED",
                    hopCount = packet.hopCount,
                    ttl = packet.ttl,
                    timestamp = System.currentTimeMillis(),
                    note = if (packet.hopCount > 0) "Received via ${packet.hopCount} hop(s)" else "Direct delivery"
                )
            )

            if (isForMe) {
                sendDeliveredAck(endpointId, prof, packet.originId, packet.packetId)
            }
        }

        if (!isForMe) {
            relayPacketIfAllowed(endpointId, packet, prof.deviceId)
        }
    }

    private suspend fun deriveAesKeyForPeer(
        myDeviceId: String,
        peerDeviceId: String,
        peerPublicKeyB64: String
    ): ByteArray? = runCatching {
        val myKeys = crypto.getOrCreateIdentity()
        crypto.derivePeerAesKey(
            myPrivateKey = myKeys.privateKey,
            peerPublicKey = crypto.decodeKeyB64(peerPublicKeyB64),
            myDeviceId = myDeviceId,
            peerDeviceId = peerDeviceId
        )
    }.getOrNull()

    private suspend fun nextOutgoingAckSeq(myId: String, peerId: String): Long =
        database.withTransaction {
            val conversationId = canonicalConversationId(myId, peerId)
            val state = dao.getAckState(conversationId) ?: AckStateEntity(conversationId)
            // Keep compatibility with peers that previously received timestamp-based ACK sequences.
            val next = maxOf(System.currentTimeMillis().coerceAtLeast(1L), Math.addExact(state.lastOutgoing, 1L))
            dao.saveAckState(state.copy(lastOutgoing = next))
            next
        }

    private suspend fun handleDuplicateDirectChatPacket(
        endpointId: String,
        packet: WirePacket,
        prof: UserProfilePrefs
    ) {
        val peer = dao.getPeer(packet.originId) ?: return
        if (peer.blocked) return
        val pubB64 = peer.publicKeyB64 ?: return
        val existing = dao.getMessage(packet.packetId) ?: return
        if (existing.senderId != peer.deviceId || existing.recipientId != prof.deviceId) return

        val obj = runCatching { JSONObject(packet.payloadJson) }.getOrNull() ?: return
        val ciphertextB64 = obj.optString("ciphertextB64")
        val seq = obj.optLong("seqNumber", 0L)
        if (seq != existing.seqNumber || ciphertextB64.isBlank()) return

        val aesKey = deriveAesKeyForPeer(prof.deviceId, peer.deviceId, pubB64) ?: return
        val decryptedOk = runCatching {
            crypto.decrypt(aesKey, EncryptedPayloadBox(ciphertextB64, seq), peer.deviceId, prof.deviceId)
            true
        }.getOrDefault(false)
        if (decryptedOk) {
            sendDeliveredAck(endpointId, prof, packet.originId, packet.packetId)
        }
    }

    private suspend fun handleAuthenticatedAckPacket(
        packet: WirePacket,
        prof: UserProfilePrefs,
        expectedAckType: String
    ) {
        val peer = dao.getPeer(packet.originId) ?: return
        if (peer.blocked) return
        val pubB64 = peer.publicKeyB64 ?: return
        val aesKey = deriveAesKeyForPeer(prof.deviceId, peer.deviceId, pubB64) ?: return
        val expectedConvId = canonicalConversationId(prof.deviceId, peer.deviceId)
        deliveryMutex.withLock {
            database.withTransaction {
                val state = dao.getAckState(expectedConvId) ?: AckStateEntity(expectedConvId)

                val verified = verifyAndParseAuthenticatedAck(
                    crypto = crypto,
                    aesKey = aesKey,
                    expectedAckType = expectedAckType,
                    expectedSenderId = peer.deviceId,
                    expectedRecipientId = prof.deviceId,
                    expectedConversationId = expectedConvId,
                    packetId = packet.packetId,
                    payloadJson = packet.payloadJson,
                    currentHighestSeq = state.highestIncoming,
                    currentWindowMask = state.incomingMask
                )
                if (verified == null) {
                    _errors.tryEmit("Rejected forged or replayed ACK from ${packet.originName}")
                    return@withTransaction
                }

                dao.saveAckState(
                    state.copy(
                        highestIncoming = verified.replayUpdate.newHighestSeq,
                        incomingMask = verified.replayUpdate.newWindowMask
                    )
                )
                val targetStatus = if (expectedAckType == AckType.READ) {
                    MessageDeliveryStatus.READ
                } else {
                    MessageDeliveryStatus.DELIVERED
                }

                for (msgId in verified.ack.messageIds) {
                    val existing = dao.getMessage(msgId) ?: continue
                    if (existing.senderId == prof.deviceId &&
                        existing.recipientId == peer.deviceId &&
                        existing.conversationId == peer.deviceId
                    ) {
                        advanceMessageStatus(msgId, targetStatus)
                        dao.removePendingPacket(msgId)
                    }
                }
            }
        }
    }

    private suspend fun sendDeliveredAck(
        endpointId: String,
        prof: UserProfilePrefs,
        targetDeviceId: String,
        deliveredMessageId: String
    ) {
        val peer = dao.getPeer(targetDeviceId) ?: return
        if (peer.blocked) return
        val pubB64 = peer.publicKeyB64 ?: return
        val aesKey = deriveAesKeyForPeer(prof.deviceId, targetDeviceId, pubB64) ?: return

        val ackPacketId = UUID.randomUUID().toString()
        val ackSeq = nextOutgoingAckSeq(prof.deviceId, targetDeviceId)
        val canonicalConvId = canonicalConversationId(prof.deviceId, targetDeviceId)
        val authPayload = buildAuthenticatedAckPayload(
            crypto = crypto,
            aesKey = aesKey,
            ackType = AckType.DELIVERED,
            senderId = prof.deviceId,
            recipientId = targetDeviceId,
            conversationId = canonicalConvId,
            packetId = ackPacketId,
            ackSeq = ackSeq,
            messageIds = listOf(deliveredMessageId)
        )
        val ack = WirePacket(
            type = PacketType.ACK_DELIVERED,
            packetId = ackPacketId,
            originId = prof.deviceId,
            originName = effectiveName(prof),
            targetId = targetDeviceId,
            ttl = MeshRouter.MAX_TTL,
            hopCount = 0,
            trail = listOf(prof.deviceId),
            timestampMs = System.currentTimeMillis(),
            payloadJson = authPayload
        )
        runCatching { transport.sendBytes(endpointId, ack.toJsonBytes()) }
    }

    private suspend fun relayPacketIfAllowed(fromEndpointId: String, packet: WirePacket, myDeviceId: String) {
        if (!meshRouter.shouldRelay(myDeviceId, packet.originId, packet.targetId, packet.ttl, packet.trail)) {
            return
        }
        val forwarded = packet.copy(
            ttl = packet.ttl - 1,
            hopCount = packet.hopCount + 1,
            trail = packet.trail + myDeviceId
        )
        val bytes = forwarded.toJsonBytes()
        var relayedCount = 0
        for (ep in connectedEndpoints) {
            if (ep != fromEndpointId) {
                runCatching {
                    transport.sendBytes(ep, bytes)
                    relayedCount++
                }
            }
        }
        if (relayedCount > 0) {
            dao.insertMeshLog(
                MeshLogEntity(
                    packetId = packet.packetId,
                    fromDevice = packet.originName,
                    toDevice = packet.targetId,
                    action = "RELAYED",
                    hopCount = forwarded.hopCount,
                    ttl = forwarded.ttl,
                    timestamp = System.currentTimeMillis(),
                    note = "Forwarded opaque E2EE packet to $relayedCount neighbor(s)"
                )
            )
        }
    }

    /**
     * Immediately attempts queued/unacked packets when a peer reconnects.
     * Packets stay in `pending_packets` until authenticated `ACK_DELIVERED` or `ACK_READ` confirms arrival.
     */
    private suspend fun flushPendingPacketsFor(peerDeviceId: String) {
        val now = System.currentTimeMillis()
        deliveryMutex.withLock {
            for (packet in dao.getPendingPacketsForTarget(peerDeviceId)) {
                if (dao.getMessage(packet.packetId)?.kind == "text") {
                    dao.enqueuePendingPacket(packet.copy(nextRetryAt = now))
                }
            }
        }
        processDuePendingRetries(now)
    }

    suspend fun retryMessage(messageId: String): Result<Unit> {
        val profile = profileFlow.first()
        val message = dao.getMessage(messageId)
        if (message == null || message.senderId != profile.deviceId ||
            message.status != MessageDeliveryStatus.FAILED
        ) return Result.failure(IllegalStateException("Message is no longer available to retry"))

        if (message.kind == "sos") {
            return if (sendSos(message.text.orEmpty(), messageId)) Result.success(Unit)
            else Result.failure(IllegalStateException("No nearby peer accepted the SOS broadcast"))
        }
        if (message.kind != "text") {
            return deliveryMutex.withLock {
                val current = dao.getMessage(messageId)
                val file = current?.attachmentPath?.let(::File)
                if (current?.status != MessageDeliveryStatus.FAILED || file == null || !file.isFile) {
                    return@withLock Result.failure(IllegalStateException("Attachment is no longer available"))
                }
                val mimeType = java.net.URLConnection.guessContentTypeFromName(file.name) ?: "application/octet-stream"
                sendAttachment(current.conversationId, file, current.kind, mimeType, messageId)
            }
        }

        val now = System.currentTimeMillis()
        val requeued = deliveryMutex.withLock {
            database.withTransaction {
                if (dao.getMessage(messageId)?.status != MessageDeliveryStatus.FAILED) return@withTransaction false
                val packet = dao.getPendingPacket(messageId) ?: return@withTransaction false
                dao.enqueuePendingPacket(packet.copy(retryCount = 0, nextRetryAt = now))
                dao.updateMessageStatus(messageId, MessageDeliveryStatus.QUEUED)
                dao.updatePreviewStatus(message.conversationId, message.timestamp, MessageDeliveryStatus.QUEUED)
                true
            }
        }
        if (requeued) {
            processDuePendingRetries(now)
            return Result.success(Unit)
        }
        // Older releases discarded exhausted packets. Recover the saved text with a new packet ID.
        if (dao.getMessage(messageId)?.status == MessageDeliveryStatus.FAILED) {
            return sendTextMessage(
                message.conversationId, message.text, message.replyToId, message.replyToSnippet, message.forwardedFrom,
                existingRoomMessageId = message.id.takeIf { message.conversationId.startsWith("room:") }
            ).onSuccess {
                if (!message.conversationId.startsWith("room:")) dao.deleteMessage(messageId)
            }
        }
        return Result.failure(IllegalStateException("Message is no longer available to retry"))
    }

    /**
     * Periodic ACK timeout & exponential-backoff retry worker.
     * Never discards offline queued packets while zero peers are connected.
     */
    private suspend fun processDuePendingRetries(nowMs: Long) = deliveryMutex.withLock {
        val due = dao.getDuePendingPackets(nowMs)
        val hasConnections = connectedEndpoints.isNotEmpty()
        for (pkt in due) {
            val msg = dao.getMessage(pkt.packetId)
            if (msg != null && msg.kind != "text" &&
                msg.status != MessageDeliveryStatus.DELIVERED && msg.status != MessageDeliveryStatus.READ
            ) {
                database.withTransaction {
                    advanceMessageStatus(pkt.packetId, MessageDeliveryStatus.FAILED)
                    dao.enqueuePendingPacket(pkt.copy(nextRetryAt = Long.MAX_VALUE))
                }
                continue
            }
            when (evaluateRetryQueueEntry(msg?.status, pkt.retryCount, pkt.maxRetries, hasConnections)) {
                RetryDecision.DELIVERED_OR_GONE_REMOVE -> {
                    dao.removePendingPacket(pkt.packetId)
                    continue
                }
                RetryDecision.KEEP_WAITING_OFFLINE -> {
                    dao.enqueuePendingPacket(
                        pkt.copy(nextRetryAt = nowMs + computeRetryBackoffMs(0))
                    )
                    continue
                }
                RetryDecision.EXHAUSTED_FAIL_REMOVE -> {
                    database.withTransaction {
                        advanceMessageStatus(pkt.packetId, MessageDeliveryStatus.FAILED)
                        dao.enqueuePendingPacket(pkt.copy(nextRetryAt = Long.MAX_VALUE))
                    }
                    continue
                }
                RetryDecision.RETRY_NOW -> Unit
            }

            val directEp = deviceToEndpointId[pkt.targetDeviceId]?.takeIf { connectedEndpoints.contains(it) }
            var sentOk = false
            if (directEp != null) {
                sentOk = runCatching {
                    transport.sendBytes(directEp, pkt.wireJson.toByteArray(Charsets.UTF_8))
                    true
                }.getOrDefault(false)
            } else if (hasConnections) {
                val bytes = pkt.wireJson.toByteArray(Charsets.UTF_8)
                for (ep in connectedEndpoints) {
                    if (runCatching { transport.sendBytes(ep, bytes); true }.getOrDefault(false)) {
                        sentOk = true
                    }
                }
            }

            if (sentOk) {
                advanceMessageStatus(pkt.packetId, MessageDeliveryStatus.SENT)
            }
            val nextRetry = pkt.retryCount + 1
            dao.enqueuePendingPacket(
                pkt.copy(
                    retryCount = nextRetry,
                    sentOverWire = pkt.sentOverWire || sentOk,
                    lastAttemptAt = if (sentOk) nowMs else pkt.lastAttemptAt,
                    nextRetryAt = nowMs + computeRetryBackoffMs(nextRetry)
                )
            )
        }
    }

    private suspend fun handleFileReceived(endpointId: String, payloadId: Long, file: File) {
        _activeTransfers.value = _activeTransfers.value.filterNot { it.payloadId == payloadId }
        val payloadKey = endpointId to payloadId
        if (file.length() > MAX_FILE_BYTES + MAX_ENCRYPTED_FILE_OVERHEAD) {
            file.delete()
            pendingIncomingMeta.remove(payloadKey)
            _errors.tryEmit("Rejected incoming file: exceeds 25 MB limit")
            return
        }
        val meta = pendingIncomingMeta.remove(payloadKey)
        if (meta == null) {
            pendingUnmatchedFiles[payloadKey] = System.currentTimeMillis() to file
            return
        }
        val prof = profileFlow.first()
        val msgId = meta.metaMessageId.takeIf { it.isNotBlank() }
        finalizeReceivedFile(endpointId, msgId, meta, file, prof)
    }

    private suspend fun finalizeReceivedFile(
        endpointId: String,
        metaMessageId: String?,
        meta: IncomingFileMeta,
        encryptedFile: File,
        prof: UserProfilePrefs
    ) {
        val peer = dao.getPeer(meta.senderId)
        val pubB64 = peer?.publicKeyB64
        if (peer == null || peer.blocked || pubB64.isNullOrBlank()) {
            encryptedFile.delete()
            _errors.tryEmit("Rejected file ${meta.fileName}: missing or blocked peer X25519 key")
            return
        }
        if (!isValidIncomingFileSize(meta.fileSize) || encryptedFile.length() > MAX_FILE_BYTES + MAX_ENCRYPTED_FILE_OVERHEAD) {
            encryptedFile.delete()
            _errors.tryEmit("Rejected file ${meta.fileName}: invalid or oversized file")
            return
        }
        try {
            val safeName = sanitizeFileName(meta.fileName)
            val aad = "FILE|${meta.senderId}|${prof.deviceId}|${meta.transferId}|${meta.sha256}".toByteArray(Charsets.UTF_8)
            val myKeys = crypto.getOrCreateIdentity()
            val aesKey = crypto.derivePeerAesKey(
                myPrivateKey = myKeys.privateKey,
                peerPublicKey = crypto.decodeKeyB64(pubB64),
                myDeviceId = prof.deviceId,
                peerDeviceId = peer.deviceId
            )
            val decrypted = crypto.decryptBytes(aesKey, encryptedFile.readBytes(), aad)
            if (decrypted.size.toLong() != meta.fileSize || !isValidIncomingFileSize(decrypted.size.toLong())) {
                _errors.tryEmit("Rejected file $safeName: size verification failed")
                return
            }

            val actualHash = crypto.sha256HexBytes(decrypted)
            if (actualHash != meta.sha256) {
                _errors.tryEmit("Rejected file $safeName: SHA-256 integrity mismatch")
                return
            }

            val destDir = File(context.filesDir, "received").apply { mkdirs() }
            val destFile = File(destDir, "${UUID.randomUUID().toString().take(8)}_$safeName")
            destFile.writeBytes(decrypted)

            val convId = if (meta.conversationId.startsWith("room:")) meta.conversationId else meta.senderId
            dao.insertMessage(
                MessageEntity(
                    id = metaMessageId ?: UUID.randomUUID().toString(),
                    conversationId = convId,
                    senderId = meta.senderId,
                    senderName = meta.senderName,
                    recipientId = prof.deviceId,
                    kind = meta.kind,
                    text = safeName,
                    attachmentPath = destFile.absolutePath,
                    attachmentName = safeName,
                    replyToId = null,
                    replyToSnippet = null,
                    forwardedFrom = null,
                    timestamp = meta.timestampMs,
                    status = MessageDeliveryStatus.DELIVERED,
                    isRelayed = false,
                    hopCount = 0,
                    encrypted = true,
                    seqNumber = meta.timestampMs,
                    expiresAt = null
                )
            )
            if (metaMessageId != null) {
                sendDeliveredAck(endpointId, prof, meta.senderId, metaMessageId)
            }
        } catch (e: Exception) {
            _errors.tryEmit("Encrypted file verification failed: ${e.message}")
        } finally {
            encryptedFile.delete()
        }
    }

    private suspend fun updateConvPreview(
        convId: String,
        title: String,
        isRoom: Boolean,
        text: String,
        ts: Long,
        status: MessageDeliveryStatus
    ) {
        val existing = dao.getConversation(convId)
        dao.upsertConversation(
            ConversationEntity(
                id = convId,
                isRoom = isRoom,
                title = existing?.title ?: title,
                peerDeviceId = if (isRoom) null else convId,
                roomPasswordHash = existing?.roomPasswordHash,
                roomKeyB64 = existing?.roomKeyB64,
                pendingRoomKeyB64 = existing?.pendingRoomKeyB64,
                roomLocked = existing?.roomLocked ?: false,
                pinned = existing?.pinned ?: false,
                muted = existing?.muted ?: false,
                unreadCount = existing?.unreadCount ?: 0,
                lastMessageText = text,
                lastMessageAt = ts,
                lastMessageStatus = status
            )
        )
    }

    private suspend fun broadcastToConnectedEndpoints(bytes: ByteArray): Boolean {
        var sent = false
        for (ep in connectedEndpoints) {
            if (runCatching { transport.sendBytes(ep, bytes) }.isSuccess) sent = true
        }
        return sent
    }

    private fun effectiveName(prof: UserProfilePrefs): String =
        if (prof.anonymousMode) "Anon-${prof.deviceId.take(4)}" else prof.displayName
}
