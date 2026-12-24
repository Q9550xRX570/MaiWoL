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

    private class FakeDao : DeviceDao {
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
            oldKey: String,
            oldPassphrase: String,
            password: String,
            key: String,
            passphrase: String
        ) {
            rows.value = rows.value.map {
                if (it.id == id && it.shutdownPassword == oldPassword &&
                    it.sshPrivateKey == oldKey && it.sshKeyPassphrase == oldPassphrase
                ) {
                    it.copy(shutdownPassword = password, sshPrivateKey = key, sshKeyPassphrase = passphrase)
                } else {
                    it
                }
            }
        }
        override suspend fun deleteDevice(device: DeviceEntity) = Unit
    }

    private val device = DeviceEntity(
        id = 1,
        name = "PC",
        macAddress = "AA:BB:CC:DD:EE:FF",
        shutdownPassword = "gizli şifre",
        sshPrivateKey = "KEY\nDATA",
        sshKeyPassphrase = ""
    )

    @Test
    fun secretsAreEncryptedInTheTableAndPlainInTheApp() = runBlocking {
        val table = FakeDao()
        val key = newKey()
        EncryptedDeviceDao(table, SecretCipher { key }).insertDevice(device)

        val stored = table.rows.value.single()
        assertTrue(SecretCipher.isLocked(stored.shutdownPassword))
        assertTrue(SecretCipher.isLocked(stored.sshPrivateKey))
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

        dao.encryptStoredSecrets()
        val afterFirst = table.rows.value
        dao.encryptStoredSecrets()

        assertTrue(SecretCipher.isLocked(afterFirst.single().shutdownPassword))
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
        assertTrue(SecretCipher.isLocked(read.shutdownPassword))
        broken.updateDevice(read.copy(groupName = "Ev"))

        val recovered = EncryptedDeviceDao(table, SecretCipher { key }).getDeviceById(1)!!
        assertEquals(device.copy(groupName = "Ev"), recovered)
    }

    @Test
    fun sameSecretIsStoredDifferentlyEachTime() {
        val key = newKey()
        val cipher = SecretCipher { key }
        assertNotEquals(cipher.encrypt("abc"), cipher.encrypt("abc"))
        assertFalse(SecretCipher.isLocked(SecretCipher { error("Keystore") }.encrypt("abc")))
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
