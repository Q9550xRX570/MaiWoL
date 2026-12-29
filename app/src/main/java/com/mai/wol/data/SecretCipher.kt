package com.mai.wol.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.mai.wol.network.bytesToHex
import com.mai.wol.network.hexToBytes
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Veritabanındaki gizli alanları AES-256-GCM ile şifreler.
 * Biçim: önek + hex(iv + şifreli metin). Öneksiz değerler eski sürümden kalan düz metindir.
 */
class SecretCipher(private val keyProvider: () -> SecretKey) {

    /** Anahtar deposu çalışmıyorsa değer olduğu gibi döner; kullanıcının girdiği bilgi kaybolmaz. */
    fun encrypt(value: String): String {
        if (value.isEmpty() || isEncrypted(value)) return value
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
            PREFIX + bytesToHex(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)))
        } catch (e: Exception) {
            e.printStackTrace()
            value
        }
    }

    /** Çözülemeyen değer şifreli haliyle döner; geri yazıldığında kayıtlı veri bozulmaz. */
    fun decrypt(value: String): String {
        if (!isEncrypted(value)) return value
        return try {
            val bytes = hexToBytes(value.removePrefix(PREFIX))
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
        } catch (e: Exception) {
            e.printStackTrace()
            value
        }
    }

    companion object {
        private const val PREFIX = "maiwol-enc1:"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
        private const val IV_BYTES = 12
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "maiwol_device_secrets"

        fun isEncrypted(value: String): Boolean = value.startsWith(PREFIX)

        val keystore = SecretCipher(::keystoreKey)

        @Synchronized
        private fun keystoreKey(): SecretKey {
            val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            // Anahtar varken okunamıyorsa hata fırlar; yenisini üretmek eski verileri kalıcı olarak kilitlerdi
            if (store.containsAlias(KEY_ALIAS)) return store.getKey(KEY_ALIAS, null) as SecretKey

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
