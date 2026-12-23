package com.mai.wol.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

class SecretCipherTest {

    private fun newCipher(): SecretCipher {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return SecretCipher { key }
    }

    @Test
    fun encryptedValueHidesTheTextAndOpensAgain() {
        val cipher = newCipher()
        val sealed = cipher.encrypt("doğru-şifre")

        assertTrue(SecretCipher.isEncrypted(sealed))
        assertFalse(sealed.contains("şifre"))
        assertEquals("doğru-şifre", cipher.decrypt(sealed))
        assertNotEquals(sealed, cipher.encrypt("doğru-şifre"))
    }

    @Test
    fun emptyAndOldPlainValuesPassThrough() {
        val cipher = newCipher()

        assertEquals("", cipher.encrypt(""))
        assertEquals("eski", cipher.decrypt("eski"))
    }

    @Test
    fun unreadableValueSurvivesBeingSavedAgain() {
        val sealed = newCipher().encrypt("gizli")
        val other = newCipher()

        assertEquals(sealed, other.decrypt(sealed))
        assertEquals(sealed, other.encrypt(other.decrypt(sealed)))
    }

    @Test
    fun brokenKeyStoreKeepsWhatTheUserTyped() {
        val broken = SecretCipher { throw IllegalStateException("keystore") }

        assertEquals("gizli", broken.encrypt("gizli"))
    }
}
