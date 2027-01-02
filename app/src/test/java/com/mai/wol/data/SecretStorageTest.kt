package com.mai.wol.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class SecretStorageTest {

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private class FakeDao : RoomDeviceDao {
        val rows = MutableStateFlow<List<DeviceEntity>>(emptyList())
        override fun getAllDevices(): Flow<List<DeviceEntity>> = rows
        override suspend fun getAllDevicesList() = rows.value
        override suspend fun getDeviceById(id: Long) = rows.value.firstOrNull { it.id == id }
        override suspend fun insertDevice(device: DeviceEntity): Long {
            rows.value += device
            return device.id
        }
        override suspend fun updateDevice(device: DeviceEntity) {
            rows.value = rows.value.map { if (it.id == device.id) device else it }
        }
        override suspend fun setRelay(id: Long, relayId: Long) = Unit
        override suspend fun clearRelay(relayId: Long) = Unit
        override suspend fun saveSshHostKeyIfMissing(id: Long, hostKey: String) = Unit
        override suspend fun replaceSecrets(
            id: Long,
            oldPassword: String,
            oldPrivateKey: String,
            oldPassphrase: String,
            oldTvKey: String,
            password: String,
            privateKey: String,
            passphrase: String,
            tvKey: String
        ): Int {
            val row = rows.value.single { it.id == id }
            val old = listOf(row.shutdownPassword, row.sshPrivateKey, row.sshKeyPassphrase, row.tvClientKey)
            if (old != listOf(oldPassword, oldPrivateKey, oldPassphrase, oldTvKey)) return 0
            updateDevice(
                row.copy(shutdownPassword = password, sshPrivateKey = privateKey, sshKeyPassphrase = passphrase, tvClientKey = tvKey)
            )
            return 1
        }
        override suspend fun deleteDevice(device: DeviceEntity) = Unit
    }

    private val device = DeviceEntity(
        id = 1,
        name = "PC",
        macAddress = "AA:BB:CC:DD:EE:FF",
        shutdownPassword = "gizli şifre",
        sshPrivateKey = "KEY\nDATA",
        sshKeyPassphrase = "",
        tvClientKey = "tv anahtarı"
    )

    @Test
    fun secretsAreEncryptedInTheTableAndPlainInTheApp() = runBlocking {
        val table = FakeDao()
        val key = newKey()
        EncryptedDeviceDao(table, SecretCipher { key }).insertDevice(device)

        val stored = table.rows.value.single()
        assertTrue(SecretCipher.isEncrypted(stored.shutdownPassword))
        assertTrue(SecretCipher.isEncrypted(stored.sshPrivateKey))
        assertTrue(SecretCipher.isEncrypted(stored.tvClientKey))
        assertEquals("", stored.sshKeyPassphrase)
        assertEquals("PC", stored.name)

        // A new instance has an empty cache, like after an app restart.
        val reopened = EncryptedDeviceDao(table, SecretCipher { key })
        assertEquals(device, reopened.getDeviceById(1))
        assertEquals(listOf(device), reopened.getAllDevices().first())
    }

    @Test
    fun plainRowsFromOlderVersionsAreEncryptedOnce() = runBlocking {
        val table = FakeDao().apply { insertDevice(device) }
        val key = newKey()
        val dao = EncryptedDeviceDao(table, SecretCipher { key })
        assertEquals(device, dao.getDeviceById(1))

        assertEquals(1, dao.encryptExistingSecrets())
        val afterFirst = table.rows.value
        assertEquals(0, dao.encryptExistingSecrets())

        assertTrue(SecretCipher.isEncrypted(afterFirst.single().shutdownPassword))
        assertEquals(afterFirst, table.rows.value)
        assertEquals(device, dao.getDeviceById(1))
    }

    @Test
    fun unreadableSecretSurvivesSavingTheDevice() = runBlocking {
        val table = FakeDao()
        val key = newKey()
        EncryptedDeviceDao(table, SecretCipher { key }).insertDevice(device)

        val broken = EncryptedDeviceDao(table, SecretCipher { error("Keystore") })
        val read = broken.getDeviceById(1)!!
        assertTrue(SecretCipher.isEncrypted(read.shutdownPassword))
        broken.updateDevice(read.copy(groupName = "Ev"))

        val recovered = EncryptedDeviceDao(table, SecretCipher { key }).getDeviceById(1)!!
        assertEquals(device.copy(groupName = "Ev"), recovered)
    }

    @Test
    fun secretsFromTestBuildsStillOpen() {
        val key = newKey()
        val stored = SecretCipher { key }.encrypt("gizli").replace("maiwol-enc1:", "maiwol-enc-1:")
        assertTrue(SecretCipher.isEncrypted(stored))
        assertEquals("gizli", SecretCipher { key }.decrypt(stored))
    }

    @Test
    fun sameSecretIsStoredDifferentlyEachTime() {
        val key = newKey()
        val cipher = SecretCipher { key }
        assertNotEquals(cipher.encrypt("abc"), cipher.encrypt("abc"))
        assertFalse(SecretCipher.isEncrypted(SecretCipher { error("Keystore") }.encrypt("abc")))
    }

    @Test
    fun backupKeyMatchesTheStandardPbkdf2() {
        val salt = ByteArray(16) { it.toByte() }
        val password = "uzun parola ğüşİ 42"
        val expected = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, 10_000, 256)).encoded

        assertArrayEquals(expected, BackupManager.deriveKey(password, salt, 10_000))
    }
}
