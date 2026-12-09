package com.nearchat.data.crypto

import com.google.crypto.tink.subtle.AesGcmJce
import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.subtle.Random
import com.google.crypto.tink.subtle.X25519
import java.security.MessageDigest
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

data class LocalIdentityKeys(
    val privateKey: ByteArray,
    val publicKey: ByteArray
)

data class EncryptedPayloadBox(
    val ciphertextB64: String,
    val seqNumber: Long
)

data class ReplayWindowResult(
    val accepted: Boolean,
    val newHighestSeq: Long,
    val newWindowMask: Long
)

/**
 * Production E2EE engine built on Google Tink (pure Java/Kotlin, works on Android API 26–35 and JVM tests):
 * - X25519 Elliptic Curve Diffie-Hellman (32-byte keys)
 * - HKDF-SHA256 shared secret & per-call session key derivation
 * - AES-256-GCM authenticated encryption with unique random 96-bit nonce per message/frame/file
 * - 64-bit sliding replay window for in-order & slightly out-of-order mesh packets
 */
@Singleton
class CryptoEngine @Inject constructor(
    private val keyStorage: IdentityKeyStorage
) {
    companion object {
        private val HKDF_INFO_DIRECT = "NearChat-E2EE-Direct-v1".toByteArray(Charsets.UTF_8)
        private val HKDF_INFO_CALL = "NearChat-E2EE-Call-v1".toByteArray(Charsets.UTF_8)
        private val HKDF_INFO_PUBLIC_CHANNEL = "NearChat-Public-Channel-v1".toByteArray(Charsets.UTF_8)

        /**
         * 64-packet sliding replay window.
         * - Rejects seq <= 0
         * - Accepts seq > highestSeq (shifts window forward)
         * - Rejects seq <= highestSeq - 64 (stale/replayed)
         * - Accepts seq in [highestSeq - 63 .. highestSeq] iff its bit in windowMask is 0, then sets that bit
         */
        fun evaluateReplayWindow(seq: Long, highestSeq: Long, windowMask: Long): ReplayWindowResult {
            if (seq <= 0L) {
                return ReplayWindowResult(accepted = false, newHighestSeq = highestSeq, newWindowMask = windowMask)
            }
            if (highestSeq <= 0L) {
                return ReplayWindowResult(accepted = true, newHighestSeq = seq, newWindowMask = 1L)
            }
            if (seq > highestSeq) {
                val shift = (seq - highestSeq).toInt()
                val shiftedMask = if (shift >= 64) 0L else (windowMask shl shift)
                return ReplayWindowResult(accepted = true, newHighestSeq = seq, newWindowMask = shiftedMask or 1L)
            }
            val diff = (highestSeq - seq).toInt()
            if (diff >= 64) {
                return ReplayWindowResult(accepted = false, newHighestSeq = highestSeq, newWindowMask = windowMask)
            }
            val bit = 1L shl diff
            if ((windowMask and bit) != 0L) {
                return ReplayWindowResult(accepted = false, newHighestSeq = highestSeq, newWindowMask = windowMask)
            }
            return ReplayWindowResult(accepted = true, newHighestSeq = highestSeq, newWindowMask = windowMask or bit)
        }
    }

    @Synchronized
    fun getOrCreateIdentity(): LocalIdentityKeys {
        val existingPriv = keyStorage.loadWrappedPrivateKey()
        if (existingPriv != null && existingPriv.size == 32) {
            return LocalIdentityKeys(
                privateKey = existingPriv,
                publicKey = X25519.publicFromPrivate(existingPriv)
            )
        }
        return rotateIdentity()
    }

    @Synchronized
    fun rotateIdentity(): LocalIdentityKeys {
        val freshPriv = X25519.generatePrivateKey()
        keyStorage.saveWrappedPrivateKey(freshPriv)
        return LocalIdentityKeys(
            privateKey = freshPriv,
            publicKey = X25519.publicFromPrivate(freshPriv)
        )
    }

    @Synchronized
    fun clearStoredIdentity() {
        keyStorage.clearKeys()
    }

    fun derivePeerAesKey(
        myPrivateKey: ByteArray,
        peerPublicKey: ByteArray,
        myDeviceId: String,
        peerDeviceId: String
    ): ByteArray {
        require(myPrivateKey.size == 32) { "Invalid X25519 private key length" }
        require(peerPublicKey.size == 32) { "Invalid X25519 public key length" }
        val sharedSecret = X25519.computeSharedSecret(myPrivateKey, peerPublicKey)
        val orderedIds = listOf(myDeviceId, peerDeviceId).sorted().joinToString("|").toByteArray(Charsets.UTF_8)
        val salt = MessageDigest.getInstance("SHA-256").digest(orderedIds)
        return Hkdf.computeHkdf("HmacSha256", sharedSecret, salt, HKDF_INFO_DIRECT, 32)
    }

    fun deriveCallSessionAesKey(
        myPrivateKey: ByteArray,
        peerPublicKey: ByteArray,
        myDeviceId: String,
        peerDeviceId: String,
        callId: String
    ): ByteArray {
        require(myPrivateKey.size == 32) { "Invalid X25519 private key length" }
        require(peerPublicKey.size == 32) { "Invalid X25519 public key length" }
        val sharedSecret = X25519.computeSharedSecret(myPrivateKey, peerPublicKey)
        val orderedIds = listOf(myDeviceId, peerDeviceId).sorted().joinToString("|")
        val salt = MessageDigest.getInstance("SHA-256").digest("$orderedIds|$callId".toByteArray(Charsets.UTF_8))
        return Hkdf.computeHkdf("HmacSha256", sharedSecret, salt, HKDF_INFO_CALL, 32)
    }

    fun generateRandomRoomKey(): ByteArray = Random.randBytes(32)

    fun derivePublicChannelKey(channelId: String): ByteArray {
        val salt = MessageDigest.getInstance("SHA-256").digest(channelId.toByteArray(Charsets.UTF_8))
        return Hkdf.computeHkdf("HmacSha256", channelId.toByteArray(Charsets.UTF_8), salt, HKDF_INFO_PUBLIC_CHANNEL, 32)
    }

    fun encrypt(
        aesKey256: ByteArray,
        plaintext: ByteArray,
        senderId: String,
        recipientId: String,
        seqNumber: Long
    ): EncryptedPayloadBox {
        val aad = "$senderId|$recipientId|$seqNumber".toByteArray(Charsets.UTF_8)
        val combined = encryptBytes(aesKey256, plaintext, aad)
        val b64 = Base64.getEncoder().encodeToString(combined)
        return EncryptedPayloadBox(ciphertextB64 = b64, seqNumber = seqNumber)
    }

    fun decrypt(
        aesKey256: ByteArray,
        box: EncryptedPayloadBox,
        senderId: String,
        recipientId: String
    ): ByteArray {
        val aad = "$senderId|$recipientId|${box.seqNumber}".toByteArray(Charsets.UTF_8)
        val combined = Base64.getDecoder().decode(box.ciphertextB64)
        return decryptBytes(aesKey256, combined, aad)
    }

    fun encryptBytes(aesKey256: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray =
        AesGcmJce(aesKey256).encrypt(plaintext, aad)

    fun decryptBytes(aesKey256: ByteArray, ciphertextWithIv: ByteArray, aad: ByteArray): ByteArray =
        AesGcmJce(aesKey256).decrypt(ciphertextWithIv, aad)

    fun computeSafetyFingerprint(pubA: ByteArray, pubB: ByteArray): String {
        val b64A = Base64.getEncoder().encodeToString(pubA)
        val b64B = Base64.getEncoder().encodeToString(pubB)
        val canonical = listOf(b64A, b64B).sorted().joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return (0 until 24 step 2).joinToString(" ") { idx ->
            val group = ((digest[idx].toInt() and 0xff) shl 8) or (digest[idx + 1].toInt() and 0xff)
            (group % 100000).toString().padStart(5, '0')
        }
    }

    fun encodeKeyB64(key: ByteArray): String = Base64.getEncoder().encodeToString(key)
    fun decodeKeyB64(b64: String): ByteArray = Base64.getDecoder().decode(b64)

    fun sha256Hex(value: String): String = sha256HexBytes(value.toByteArray(Charsets.UTF_8))

    fun sha256HexBytes(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
