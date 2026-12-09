package com.nearchat

import com.nearchat.data.crypto.CryptoEngine
import com.nearchat.data.crypto.IdentityKeyStorage
import org.junit.Assert.*
import org.junit.Test

private class InMemoryKeyStorage : IdentityKeyStorage {
    private var key: ByteArray? = null
    override fun loadWrappedPrivateKey(): ByteArray? = key
    override fun saveWrappedPrivateKey(rawPrivateKey: ByteArray) { key = rawPrivateKey.copyOf() }
    override fun clearKeys() { key = null }
}

class CryptoEngineTest {

    @Test
    fun x25519HkdfAesGcmRoundTripAndReplayBinding() {
        val aliceEngine = CryptoEngine(InMemoryKeyStorage())
        val bobEngine = CryptoEngine(InMemoryKeyStorage())

        val aliceId = aliceEngine.getOrCreateIdentity()
        val bobId = bobEngine.getOrCreateIdentity()

        val aliceAes = aliceEngine.derivePeerAesKey(aliceId.privateKey, bobId.publicKey, "alice", "bob")
        val bobAes = bobEngine.derivePeerAesKey(bobId.privateKey, aliceId.publicKey, "bob", "alice")

        val plaintext = "Offline encrypted packet".toByteArray(Charsets.UTF_8)
        val box = aliceEngine.encrypt(aliceAes, plaintext, senderId = "alice", recipientId = "bob", seqNumber = 1L)
        val decrypted = bobEngine.decrypt(bobAes, box, senderId = "alice", recipientId = "bob")

        assertArrayEquals(plaintext, decrypted)
        assertEquals(
            aliceEngine.computeSafetyFingerprint(aliceId.publicKey, bobId.publicKey),
            bobEngine.computeSafetyFingerprint(bobId.publicKey, aliceId.publicKey)
        )
    }

    @Test(expected = Exception::class)
    fun tamperedSequenceAadFailsDecryption() {
        val aliceEngine = CryptoEngine(InMemoryKeyStorage())
        val bobEngine = CryptoEngine(InMemoryKeyStorage())

        val aliceId = aliceEngine.getOrCreateIdentity()
        val bobId = bobEngine.getOrCreateIdentity()
        val aes = aliceEngine.derivePeerAesKey(aliceId.privateKey, bobId.publicKey, "alice", "bob")

        val box = aliceEngine.encrypt(aes, "Secret".toByteArray(), "alice", "bob", seqNumber = 5L)
        bobEngine.decrypt(aes, box.copy(seqNumber = 6L), "alice", "bob")
    }

    @Test
    fun identityRotationCallKeyAndRandomRoomKeyWork() {
        val alice = CryptoEngine(InMemoryKeyStorage())
        val bob = CryptoEngine(InMemoryKeyStorage())

        val firstKey = alice.getOrCreateIdentity()
        val rotatedKey = alice.rotateIdentity()
        assertFalse(firstKey.publicKey.contentEquals(rotatedKey.publicKey))

        val bobKey = bob.getOrCreateIdentity()
        val callAesA = alice.deriveCallSessionAesKey(rotatedKey.privateKey, bobKey.publicKey, "a", "b", "call-42")
        val callAesB = bob.deriveCallSessionAesKey(bobKey.privateKey, rotatedKey.publicKey, "b", "a", "call-42")
        assertArrayEquals(callAesA, callAesB)

        val aad = "FILE|t1|photo.jpg|deadbeef".toByteArray(Charsets.UTF_8)
        val roomKey = alice.generateRandomRoomKey()
        assertEquals(32, roomKey.size)
        val enc = alice.encryptBytes(roomKey, "file bytes".toByteArray(), aad)
        assertArrayEquals("file bytes".toByteArray(), bob.decryptBytes(roomKey, enc, aad))
    }

    @Test
    fun slidingReplayWindowAllowsOutOfOrderOnceAndRejectsDuplicatesOrStale() {
        // Accept seq 10
        val r10 = CryptoEngine.evaluateReplayWindow(seq = 10L, highestSeq = 0L, windowMask = 0L)
        assertTrue(r10.accepted)
        assertEquals(10L, r10.newHighestSeq)

        // Accept out-of-order seq 8
        val r8 = CryptoEngine.evaluateReplayWindow(seq = 8L, highestSeq = r10.newHighestSeq, windowMask = r10.newWindowMask)
        assertTrue(r8.accepted)

        // Reject duplicate seq 8
        val r8Dup = CryptoEngine.evaluateReplayWindow(seq = 8L, highestSeq = r8.newHighestSeq, windowMask = r8.newWindowMask)
        assertFalse(r8Dup.accepted)

        // Reject stale seq below 64-packet window
        val r100 = CryptoEngine.evaluateReplayWindow(seq = 100L, highestSeq = r8.newHighestSeq, windowMask = r8.newWindowMask)
        assertTrue(r100.accepted)
        val stale = CryptoEngine.evaluateReplayWindow(seq = 10L, highestSeq = r100.newHighestSeq, windowMask = r100.newWindowMask)
        assertFalse(stale.accepted)
    }
}
