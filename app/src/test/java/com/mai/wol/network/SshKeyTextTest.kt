package com.mai.wol.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SshKeyTextTest {

    private fun resource(name: String): String =
        requireNotNull(javaClass.classLoader?.getResource("sshkeys/$name")).readText()

    private fun isValid(text: String) = ShutdownManager.inspectPrivateKey(SshKeyText.normalize(text)).valid

    @Test
    fun keysSurviveEveryWayOfCopyingThem() {
        for (name in listOf("id_ed25519", "id_ed25519_protected")) {
            val key = resource(name).trim()
            val copies = mapOf(
                "unchanged" to key,
                "windows" to key.replace("\n", "\r\n"),
                "single line" to key.replace("\n", " "),
                "no breaks" to key.replace("\n", ""),
                "json" to "\"" + key.replace("\n", "\\n") + "\\n\"",
                "indented with text around it" to "Key:\n" + key.prependIndent("   ") + "\nend"
            )
            copies.forEach { (how, text) -> assertTrue("$name $how", isValid(text)) }
        }
    }

    @Test
    fun normalizingTwiceChangesNothing() {
        val once = SshKeyText.normalize(resource("id_ed25519").replace("\n", " "))
        assertEquals(once, SshKeyText.normalize(once))
    }

    @Test
    fun olderEncryptedPemAndPuttyKeysAreLeftAlone() {
        val pem = "-----BEGIN RSA PRIVATE KEY-----\nProc-Type: 4,ENCRYPTED\nDEK-Info: AES-128-CBC,00\n\nAAAA\n-----END RSA PRIVATE KEY-----\n"
        assertEquals(pem, SshKeyText.normalize(pem))
        assertEquals("PuTTY-User-Key-File-3: ssh-ed25519\nEncryption: none\n", SshKeyText.normalize("PuTTY-User-Key-File-3: ssh-ed25519\r\nEncryption: none"))
    }

    @Test
    fun publicKeyIsNamed() {
        val public = resource("id_ed25519.pub")
        assertTrue(SshKeyText.isPublicKey(public))
        assertFalse(isValid(public))
        assertFalse(SshKeyText.isPublicKey(resource("id_ed25519")))
        assertFalse(isValid(""))
    }
}
