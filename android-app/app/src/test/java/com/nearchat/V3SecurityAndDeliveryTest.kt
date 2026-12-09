package com.nearchat

import com.nearchat.call.CallDirection
import com.nearchat.call.CallMediaStages
import com.nearchat.call.CallStateMachine
import com.nearchat.call.CallStatus
import com.nearchat.call.CallUiState
import com.nearchat.data.crypto.CryptoEngine
import com.nearchat.data.crypto.IdentityKeyStorage
import com.nearchat.data.db.DeliveryStatusTransitions
import com.nearchat.data.db.MessageDeliveryStatus
import com.nearchat.data.repository.AckType
import com.nearchat.data.repository.ChatRepository
import com.nearchat.data.repository.RetryDecision
import com.nearchat.data.wifidirect.WifiDirectFallbackTransport
import com.nearchat.domain.mesh.MeshRouter
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

private class TestKeyStorage : IdentityKeyStorage {
    private var key: ByteArray? = null
    override fun loadWrappedPrivateKey(): ByteArray? = key
    override fun saveWrappedPrivateKey(rawPrivateKey: ByteArray) { key = rawPrivateKey.copyOf() }
    override fun clearKeys() { key = null }
}

class V3SecurityAndDeliveryTest {

    // -------------------------------------------------------------------------
    // 1. Pending messages retained until authenticated ACK & restart recovery
    // -------------------------------------------------------------------------
    @Test
    fun pendingMessagesRetainedAcrossOfflineRestartUntilAuthenticatedAck() {
        // Offline / after app restart with 0 connected peers: NEVER exhaust or drop queued messages
        assertEquals(
            RetryDecision.KEEP_WAITING_OFFLINE,
            ChatRepository.evaluateRetryQueueEntry(
                status = MessageDeliveryStatus.QUEUED,
                retryCount = 5,
                maxRetries = 5,
                hasAnyTransportConnection = false
            )
        )

        // Connected & sent, awaiting authenticated ACK: schedule retries
        assertEquals(
            RetryDecision.RETRY_NOW,
            ChatRepository.evaluateRetryQueueEntry(
                status = MessageDeliveryStatus.SENT,
                retryCount = 2,
                maxRetries = 5,
                hasAnyTransportConnection = true
            )
        )

        // Only remove from pending queue when status reaches DELIVERED or READ
        assertEquals(
            RetryDecision.DELIVERED_OR_GONE_REMOVE,
            ChatRepository.evaluateRetryQueueEntry(
                status = MessageDeliveryStatus.DELIVERED,
                retryCount = 1,
                maxRetries = 5,
                hasAnyTransportConnection = true
            )
        )
        assertEquals(
            RetryDecision.DELIVERED_OR_GONE_REMOVE,
            ChatRepository.evaluateRetryQueueEntry(
                status = MessageDeliveryStatus.READ,
                retryCount = 1,
                maxRetries = 5,
                hasAnyTransportConnection = true
            )
        )
    }

    // -------------------------------------------------------------------------
    // 2. Forged, unauthenticated, wrong-sender, or replayed ACK rejection
    // -------------------------------------------------------------------------
    @Test
    fun authenticatedAckAcceptsValidPeerAndRejectsForgedOrReplayedAcks() {
        val alice = CryptoEngine(TestKeyStorage())
        val bob = CryptoEngine(TestKeyStorage())
        val mallory = CryptoEngine(TestKeyStorage())

        val aKeys = alice.getOrCreateIdentity()
        val bKeys = bob.getOrCreateIdentity()
        val mKeys = mallory.getOrCreateIdentity()

        val aliceBobAes = alice.derivePeerAesKey(aKeys.privateKey, bKeys.publicKey, "dev-A", "dev-B")
        val bobAliceAes = bob.derivePeerAesKey(bKeys.privateKey, aKeys.publicKey, "dev-B", "dev-A")
        val malloryAes = mallory.derivePeerAesKey(mKeys.privateKey, aKeys.publicKey, "dev-M", "dev-A")

        val convId = ChatRepository.canonicalConversationId("dev-A", "dev-B")
        val validPayload = ChatRepository.buildAuthenticatedAckPayload(
            crypto = bob,
            aesKey = bobAliceAes,
            ackType = AckType.DELIVERED,
            senderId = "dev-B",
            recipientId = "dev-A",
            conversationId = convId,
            packetId = "ack-pkt-1",
            ackSeq = 100L,
            messageIds = listOf("msg-1", "msg-2")
        )

        // Valid authenticated ACK accepted
        val validResult = ChatRepository.verifyAndParseAuthenticatedAck(
            crypto = alice,
            aesKey = aliceBobAes,
            expectedAckType = AckType.DELIVERED,
            expectedSenderId = "dev-B",
            expectedRecipientId = "dev-A",
            expectedConversationId = convId,
            packetId = "ack-pkt-1",
            payloadJson = validPayload,
            currentHighestSeq = 0L,
            currentWindowMask = 0L
        )
        assertNotNull(validResult)
        assertEquals(listOf("msg-1", "msg-2"), validResult!!.ack.messageIds)
        assertEquals(100L, validResult.replayUpdate.newHighestSeq)

        // Replayed identical ACK with same ackSeq must be REJECTED
        val replayed = ChatRepository.verifyAndParseAuthenticatedAck(
            crypto = alice,
            aesKey = aliceBobAes,
            expectedAckType = AckType.DELIVERED,
            expectedSenderId = "dev-B",
            expectedRecipientId = "dev-A",
            expectedConversationId = convId,
            packetId = "ack-pkt-1",
            payloadJson = validPayload,
            currentHighestSeq = validResult.replayUpdate.newHighestSeq,
            currentWindowMask = validResult.replayUpdate.newWindowMask
        )
        assertNull(replayed)

        // Unauthenticated plaintext ACK must be REJECTED
        val legacyPlaintext = JSONObject().put("messageId", "msg-1").toString()
        assertNull(
            ChatRepository.verifyAndParseAuthenticatedAck(
                crypto = alice,
                aesKey = aliceBobAes,
                expectedAckType = AckType.DELIVERED,
                expectedSenderId = "dev-B",
                expectedRecipientId = "dev-A",
                expectedConversationId = convId,
                packetId = "ack-pkt-2",
                payloadJson = legacyPlaintext,
                currentHighestSeq = 100L,
                currentWindowMask = 1L
            )
        )

        // Forged ACK signed with Mallory's key claiming to be dev-B must be REJECTED
        val forgedMalloryPayload = ChatRepository.buildAuthenticatedAckPayload(
            crypto = mallory,
            aesKey = malloryAes,
            ackType = AckType.DELIVERED,
            senderId = "dev-B",
            recipientId = "dev-A",
            conversationId = convId,
            packetId = "ack-pkt-3",
            ackSeq = 101L,
            messageIds = listOf("msg-1")
        )
        assertNull(
            ChatRepository.verifyAndParseAuthenticatedAck(
                crypto = alice,
                aesKey = aliceBobAes,
                expectedAckType = AckType.DELIVERED,
                expectedSenderId = "dev-B",
                expectedRecipientId = "dev-A",
                expectedConversationId = convId,
                packetId = "ack-pkt-3",
                payloadJson = forgedMalloryPayload,
                currentHighestSeq = 100L,
                currentWindowMask = 1L
            )
        )

        // Swapping packetId (AAD mismatch) must be REJECTED
        assertNull(
            ChatRepository.verifyAndParseAuthenticatedAck(
                crypto = alice,
                aesKey = aliceBobAes,
                expectedAckType = AckType.DELIVERED,
                expectedSenderId = "dev-B",
                expectedRecipientId = "dev-A",
                expectedConversationId = convId,
                packetId = "ack-pkt-DIFFERENT",
                payloadJson = validPayload,
                currentHighestSeq = 0L,
                currentWindowMask = 0L
            )
        )

        // Swapping ackType (DELIVERED -> READ downgrade/escalation) must be REJECTED
        assertNull(
            ChatRepository.verifyAndParseAuthenticatedAck(
                crypto = alice,
                aesKey = aliceBobAes,
                expectedAckType = AckType.READ,
                expectedSenderId = "dev-B",
                expectedRecipientId = "dev-A",
                expectedConversationId = convId,
                packetId = "ack-pkt-1",
                payloadJson = validPayload,
                currentHighestSeq = 0L,
                currentWindowMask = 0L
            )
        )
    }

    // -------------------------------------------------------------------------
    // 3. Lost ACK retry & exponential backoff exhaustion
    // -------------------------------------------------------------------------
    @Test
    fun retryBackoffScalesExponentiallyAndFailsOnlyWhenMaxRetriesExhaustedOnline() {
        assertEquals(8_000L, ChatRepository.computeRetryBackoffMs(0))
        assertEquals(16_000L, ChatRepository.computeRetryBackoffMs(1))
        assertEquals(32_000L, ChatRepository.computeRetryBackoffMs(2))
        assertEquals(64_000L, ChatRepository.computeRetryBackoffMs(3))
        assertEquals(128_000L, ChatRepository.computeRetryBackoffMs(4))
        assertEquals(128_000L, ChatRepository.computeRetryBackoffMs(99))

        assertEquals(
            RetryDecision.EXHAUSTED_FAIL_REMOVE,
            ChatRepository.evaluateRetryQueueEntry(
                status = MessageDeliveryStatus.SENT,
                retryCount = 5,
                maxRetries = 5,
                hasAnyTransportConnection = true
            )
        )

        assertTrue(DeliveryStatusTransitions.canAdvance(MessageDeliveryStatus.QUEUED, MessageDeliveryStatus.SENT))
        assertTrue(DeliveryStatusTransitions.canAdvance(MessageDeliveryStatus.SENT, MessageDeliveryStatus.DELIVERED))
        assertTrue(DeliveryStatusTransitions.canAdvance(MessageDeliveryStatus.DELIVERED, MessageDeliveryStatus.READ))
        assertFalse(DeliveryStatusTransitions.canAdvance(MessageDeliveryStatus.DELIVERED, MessageDeliveryStatus.DELIVERED))
        assertFalse(DeliveryStatusTransitions.canAdvance(MessageDeliveryStatus.DELIVERED, MessageDeliveryStatus.FAILED))
        assertFalse(DeliveryStatusTransitions.canAdvance(MessageDeliveryStatus.READ, MessageDeliveryStatus.FAILED))
        assertTrue(DeliveryStatusTransitions.canAdvance(MessageDeliveryStatus.SENT, MessageDeliveryStatus.FAILED))
    }

    // -------------------------------------------------------------------------
    // 4. Duplicate packet handling (mesh dedup + replay window)
    // -------------------------------------------------------------------------
    @Test
    fun duplicatePacketDetectionAndReplayWindowWorkIdempotently() {
        val router = MeshRouter()
        assertFalse(router.markAndCheckDuplicate("msg-dup-1"))
        assertTrue(router.markAndCheckDuplicate("msg-dup-1"))

        val seq1 = CryptoEngine.evaluateReplayWindow(10L, 0L, 0L)
        assertTrue(seq1.accepted)
        val seqDup = CryptoEngine.evaluateReplayWindow(10L, seq1.newHighestSeq, seq1.newWindowMask)
        assertFalse(seqDup.accepted)

        // Out-of-order earlier unseen sequence (9) is accepted once, then rejected if replayed
        val seqOlder = CryptoEngine.evaluateReplayWindow(9L, seq1.newHighestSeq, seq1.newWindowMask)
        assertTrue(seqOlder.accepted)
        val seqOlderDup = CryptoEngine.evaluateReplayWindow(9L, seqOlder.newHighestSeq, seqOlder.newWindowMask)
        assertFalse(seqOlderDup.accepted)
    }

    // -------------------------------------------------------------------------
    // 5. Encrypted file metadata
    // -------------------------------------------------------------------------
    @Test
    fun encryptedFileMetaHidesSensitiveFieldsPreservesMetaMessageIdAndRejectsTamperedAad() {
        val alice = CryptoEngine(TestKeyStorage())
        val bob = CryptoEngine(TestKeyStorage())
        val aKeys = alice.getOrCreateIdentity()
        val bKeys = bob.getOrCreateIdentity()

        val aliceAes = alice.derivePeerAesKey(aKeys.privateKey, bKeys.publicKey, "dev-A", "dev-B")
        val bobAes = bob.derivePeerAesKey(bKeys.privateKey, aKeys.publicKey, "dev-B", "dev-A")

        val jsonStr = ChatRepository.buildEncryptedFileMetaJson(
            crypto = alice,
            aesKey = aliceAes,
            senderId = "dev-A",
            recipientId = "dev-B",
            payloadId = 42L,
            transferId = "tr-101",
            fileName = "../../secret_tax_return.pdf",
            fileSize = 1024L,
            mimeType = "application/pdf",
            sha256 = "abcd1234".repeat(8),
            kind = "document",
            conversationId = "dev-B"
        )

        assertFalse(jsonStr.contains("secret_tax_return"))
        assertFalse(jsonStr.contains("application/pdf"))
        assertFalse(jsonStr.contains("abcd1234".repeat(8)))
        val outer = JSONObject(jsonStr)
        assertEquals(42L, outer.getLong("payloadId"))
        assertEquals("tr-101", outer.getString("transferId"))
        assertTrue(outer.getString("metaCiphertextB64").isNotBlank())

        val parsed = ChatRepository.parseEncryptedFileMetaJson(
            crypto = bob,
            aesKey = bobAes,
            senderId = "dev-A",
            senderName = "Alice",
            recipientId = "dev-B",
            payloadJson = jsonStr,
            timestampMs = 123456L,
            metaMessageId = "file-msg-42"
        )
        assertNotNull(parsed)
        assertEquals(42L, parsed!!.first)
        assertEquals("secret_tax_return.pdf", parsed.second.fileName)
        assertEquals(1024L, parsed.second.fileSize)
        assertEquals("application/pdf", parsed.second.mimeType)
        assertEquals("abcd1234".repeat(8), parsed.second.sha256)
        assertEquals("file-msg-42", parsed.second.metaMessageId)

        val wrongRecipient = ChatRepository.parseEncryptedFileMetaJson(
            crypto = bob,
            aesKey = bobAes,
            senderId = "dev-A",
            senderName = "Alice",
            recipientId = "dev-C",
            payloadJson = jsonStr,
            timestampMs = 123456L,
            metaMessageId = "file-msg-42"
        )
        assertNull(wrongRecipient)

        assertFalse(ChatRepository.isValidIncomingFileSize(0L))
        assertFalse(ChatRepository.isValidIncomingFileSize(-5L))
        assertTrue(ChatRepository.isValidIncomingFileSize(ChatRepository.MAX_FILE_BYTES))
        assertFalse(ChatRepository.isValidIncomingFileSize(ChatRepository.MAX_FILE_BYTES + 1L))
    }

    // -------------------------------------------------------------------------
    // 6 & 7. Explicit Call State Machine + Failed Media Connection
    // -------------------------------------------------------------------------
    @Test
    fun callStateMachineEnforcesExplicitMediaAndVideoFrameGatingAndFailurePaths() {
        // Invalid shortcuts must be rejected
        assertFalse(CallStateMachine.isValidTransition(CallStatus.IDLE, CallStatus.ACTIVE))
        assertFalse(CallStateMachine.isValidTransition(CallStatus.RINGING, CallStatus.ACTIVE))
        assertFalse(CallStateMachine.isValidTransition(CallStatus.CONNECTING, CallStatus.VIDEO_CONNECTED))
        assertFalse(CallStateMachine.isValidTransition(CallStatus.MEDIA_NEGOTIATING, CallStatus.ACTIVE))

        // Valid progression sequence
        assertTrue(CallStateMachine.isValidTransition(CallStatus.IDLE, CallStatus.RINGING))
        assertTrue(CallStateMachine.isValidTransition(CallStatus.RINGING, CallStatus.CONNECTING))
        assertTrue(CallStateMachine.isValidTransition(CallStatus.CONNECTING, CallStatus.MEDIA_NEGOTIATING))
        assertTrue(CallStateMachine.isValidTransition(CallStatus.MEDIA_NEGOTIATING, CallStatus.AUDIO_CONNECTED))
        assertTrue(CallStateMachine.isValidTransition(CallStatus.AUDIO_CONNECTED, CallStatus.VIDEO_CONNECTED))
        assertTrue(CallStateMachine.isValidTransition(CallStatus.VIDEO_CONNECTED, CallStatus.ACTIVE))
        assertTrue(CallStateMachine.isValidTransition(CallStatus.MEDIA_NEGOTIATING, CallStatus.FAILED))
        assertTrue(CallStateMachine.isValidTransition(CallStatus.FAILED, CallStatus.DISCONNECTED))

        // Audio-only call cannot enter AUDIO_CONNECTED or ACTIVE before remote authenticated audio arrives
        val negStages = CallMediaStages(
            signalingConnected = true,
            voiceTransportConnected = true,
            audioCaptureInitialized = true,
            remoteAudioReceived = false
        )
        assertEquals(
            listOf(CallStatus.MEDIA_NEGOTIATING),
            CallStateMachine.computeMediaProgression(CallStatus.MEDIA_NEGOTIATING, isVideo = false, stages = negStages)
        )

        // Voice-only call promotes AUDIO_CONNECTED -> ACTIVE once remote audio decoded
        val audioReadyStages = negStages.copy(remoteAudioReceived = true)
        assertEquals(
            listOf(CallStatus.AUDIO_CONNECTED, CallStatus.ACTIVE),
            CallStateMachine.computeMediaProgression(CallStatus.MEDIA_NEGOTIATING, isVideo = false, stages = audioReadyStages)
        )

        // Video call waits in AUDIO_CONNECTED until first video frame rendered -> VIDEO_CONNECTED -> ACTIVE
        val videoDecodingOnly = audioReadyStages.copy(videoTcpConnected = true, videoDecoderInitialized = true, firstVideoFrameRendered = false)
        assertEquals(
            listOf(CallStatus.AUDIO_CONNECTED),
            CallStateMachine.computeMediaProgression(CallStatus.AUDIO_CONNECTED, isVideo = true, stages = videoDecodingOnly)
        )

        val firstFrameRendered = videoDecodingOnly.copy(firstVideoFrameRendered = true)
        assertEquals(
            listOf(CallStatus.VIDEO_CONNECTED, CallStatus.ACTIVE),
            CallStateMachine.computeMediaProgression(CallStatus.AUDIO_CONNECTED, isVideo = true, stages = firstFrameRendered)
        )

        // Video media failure falls back to audio-only ACTIVE safely (or FAILED -> DISCONNECTED if audio never worked)
        val uiState = CallUiState(
            callId = "call-1",
            peerId = "p-1",
            peerName = "Bob",
            isVideo = true,
            direction = CallDirection.OUTGOING,
            status = CallStatus.AUDIO_CONNECTED,
            stages = audioReadyStages
        )
        assertTrue(uiState.isVoiceFlowing)
        assertFalse(uiState.isVideoFlowing)
    }

    // -------------------------------------------------------------------------
    // 8. Authenticated TCP handshake + Peer verification + Timeouts
    // -------------------------------------------------------------------------
    @Test
    fun wifiDirectAuthenticatedTcpHandshakeVerifiesPeerAndHandlesTimeoutsAndWrongKeys() = runBlocking {
        assertNull(WifiDirectFallbackTransport.normalizeValidMac("02:00:00:00:00:00"))
        assertEquals("aa:bb:cc:dd:ee:ff", WifiDirectFallbackTransport.normalizeValidMac("aa:bb:cc:dd:ee:ff"))
        assertTrue(WifiDirectFallbackTransport.isSameWifiDirectGroup(true, "192.168.49.1", true, "192.168.49.1"))
        assertFalse(WifiDirectFallbackTransport.isSameWifiDirectGroup(true, "192.168.49.1", false, "192.168.49.1"))

        val caller = CryptoEngine(TestKeyStorage())
        val callee = CryptoEngine(TestKeyStorage())
        val rogue = CryptoEngine(TestKeyStorage())
        val callerKeys = caller.getOrCreateIdentity()
        val calleeKeys = callee.getOrCreateIdentity()
        val rogueKeys = rogue.getOrCreateIdentity()

        val callerCallKey = caller.deriveCallSessionAesKey(callerKeys.privateKey, calleeKeys.publicKey, "dev-A", "dev-B", "call-42")
        val calleeCallKey = callee.deriveCallSessionAesKey(calleeKeys.privateKey, callerKeys.publicKey, "dev-B", "dev-A", "call-42")
        val wrongKey = rogue.deriveCallSessionAesKey(rogueKeys.privateKey, callerKeys.publicKey, "dev-R", "dev-A", "call-42")

        // 8a. Valid authenticated handshake succeeds over loopback
        val server = ServerSocket(0)
        val port = server.localPort
        val validServerThread = thread {
            server.soTimeout = 3_000
            val sock = server.accept()
            WifiDirectFallbackTransport.handleIncomingAuthenticatedProbe(
                sock = sock,
                crypto = callee,
                callId = "call-42",
                localDeviceId = "dev-B",
                expectedPeerId = "dev-A",
                callAesKey = calleeCallKey
            )
        }
        val validOk = WifiDirectFallbackTransport.performAuthenticatedTcpHandshake(
            crypto = caller,
            remoteIp = "127.0.0.1",
            port = port,
            callId = "call-42",
            localDeviceId = "dev-A",
            expectedPeerId = "dev-B",
            callAesKey = callerCallKey,
            timeoutMs = 1_500,
            maxAttempts = 1
        )
        server.close()
        validServerThread.join(2_000)
        assertTrue(validOk)

        // 8b. Rogue peer with mismatched key / identity must be REJECTED
        val rogueServer = ServerSocket(0)
        val roguePort = rogueServer.localPort
        val rogueThread = thread {
            rogueServer.soTimeout = 3_000
            val sock = rogueServer.accept()
            WifiDirectFallbackTransport.handleIncomingAuthenticatedProbe(
                sock = sock,
                crypto = rogue,
                callId = "call-42",
                localDeviceId = "dev-R",
                expectedPeerId = "dev-A",
                callAesKey = wrongKey
            )
        }
        val rogueOk = WifiDirectFallbackTransport.performAuthenticatedTcpHandshake(
            crypto = caller,
            remoteIp = "127.0.0.1",
            port = roguePort,
            callId = "call-42",
            localDeviceId = "dev-A",
            expectedPeerId = "dev-B",
            callAesKey = callerCallKey,
            timeoutMs = 800,
            maxAttempts = 1
        )
        rogueServer.close()
        rogueThread.join(2_000)
        assertFalse(rogueOk)

        // 8c. Silent responder triggers read timeout cleanly and returns false
        val silentServer = ServerSocket(0)
        val silentPort = silentServer.localPort
        val acceptedHolder = mutableListOf<java.net.Socket>()
        val silentThread = thread {
            silentServer.soTimeout = 2_000
            val s = silentServer.accept()
            acceptedHolder.add(s)
            Thread.sleep(600L)
        }
        val timedOutOk = WifiDirectFallbackTransport.performAuthenticatedTcpHandshake(
            crypto = caller,
            remoteIp = "127.0.0.1",
            port = silentPort,
            callId = "call-42",
            localDeviceId = "dev-A",
            expectedPeerId = "dev-B",
            callAesKey = callerCallKey,
            timeoutMs = 250,
            maxAttempts = 1
        )
        acceptedHolder.forEach { runCatching { it.close() } }
        silentServer.close()
        silentThread.join(2_000)
        assertFalse(timedOutOk)

        // 8d. Closed port fails cleanly within retry bounds
        val closedOk = WifiDirectFallbackTransport.performAuthenticatedTcpHandshake(
            crypto = caller,
            remoteIp = "127.0.0.1",
            port = port,
            callId = "call-42",
            localDeviceId = "dev-A",
            expectedPeerId = "dev-B",
            callAesKey = callerCallKey,
            timeoutMs = 250,
            maxAttempts = 2
        )
        assertFalse(closedOk)
    }
}
