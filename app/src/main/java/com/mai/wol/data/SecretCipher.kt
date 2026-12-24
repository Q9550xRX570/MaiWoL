package com.mai.wol.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.mai.wol.network.bytesToHex
import com.mai.wol.network.hexToBytes
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts the secrets kept in the device table. The key lives in the Android Keystore, so a copied
 * database file is not enough to read them.
 */
class SecretCipher(private val keyProvider: () -> SecretKey) {

    // Keystore calls are slow on some phones and the device list is read often.
    private val decrypted = ConcurrentHashMap<String, String>()

    /** Falls back to the plain value when the phone's Keystore is broken, so the device can still be saved. */
    fun encrypt(value: String): String {
        if (value.isEmpty() || isLocked(value)) return value
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
            val stored = PREFIX + bytesToHex(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)))
            decrypted[stored] = value
            stored
        } catch (_: Exception) {
            value
        }
    }

    /**
     * Returns plain values from older versions as they are. A value that cannot be decrypted is also
     * returned unchanged, still encrypted: saving the device again must not wipe it. See [isLocked].
     */
    fun decrypt(value: String): String {
        if (!isLocked(value)) return value
        decrypted[value]?.let { return it }
        return try {
            val bytes = hexToBytes(value.removePrefix(PREFIX))
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            val plain = String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
            decrypted[value] = plain
            plain
        } catch (_: Exception) {
            value
        }
    }

    companion object {
        private const val PREFIX = "maiwol-enc-1:"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "maiwol_device_secrets"

        /** True when the value is still encrypted, so it must not be used as a password or key. */
        fun isLocked(value: String): Boolean = value.startsWith(PREFIX)

        val keystore = SecretCipher(::keystoreKey)

        @Synchronized
        private fun keystoreKey(): SecretKey {
            val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) {
                // Never replace a key that exists but fails to load: that would lose every saved secret.
                return checkNotNull(keyStore.getKey(KEY_ALIAS, null) as? SecretKey)
            }
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
                .apply { init(spec) }
                .generateKey()
        }
    }
}
