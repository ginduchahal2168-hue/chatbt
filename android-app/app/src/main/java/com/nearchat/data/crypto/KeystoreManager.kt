package com.nearchat.data.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

interface IdentityKeyStorage {
    fun loadWrappedPrivateKey(): ByteArray?
    fun saveWrappedPrivateKey(rawPrivateKey: ByteArray)
    fun clearKeys()
}

/**
 * Wraps the device's 32-byte X25519 private key with an AES-256-GCM master key
 * stored inside AndroidKeyStore (API 26+ compatible).
 */
@Singleton
class AndroidKeystoreIdentityStorage @Inject constructor(
    @ApplicationContext private val context: Context
) : IdentityKeyStorage {

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "nearchat_identity_wrap_key_v1"
        private const val PREFS_NAME = "nearchat_secure_identity"
        private const val FIELD_CIPHER = "wrapped_x25519_priv"
        private const val FIELD_IV = "wrapped_x25519_iv"
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    override fun loadWrappedPrivateKey(): ByteArray? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cipherB64 = prefs.getString(FIELD_CIPHER, null) ?: return null
        val ivB64 = prefs.getString(FIELD_IV, null) ?: return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(128, iv))
            cipher.doFinal(Base64.decode(cipherB64, Base64.NO_WRAP))
        } catch (_: Exception) {
            null
        }
    }

    override fun saveWrappedPrivateKey(rawPrivateKey: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
        val encrypted = cipher.doFinal(rawPrivateKey)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(FIELD_CIPHER, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString(FIELD_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    override fun clearKeys() {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
