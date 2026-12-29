package com.mai.wol.data

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class BackupKeyTest {

    /** A backup made on Android 7 must open on newer phones, and the other way round. */
    @Test
    fun fallbackKeyMatchesPlatformKey() {
        val salt = ByteArray(16) { (it * 17).toByte() }
        for (pin in listOf("1234", "00000000", "98765432")) {
            val platform = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec(pin.toCharArray(), salt, 10000, 256)).encoded
            assertArrayEquals(platform, BackupManager.deriveKeyWithoutProvider(pin, salt))
        }
    }
}
