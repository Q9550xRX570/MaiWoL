package com.mai.wol.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceSecretsTest {

    private val dbName = "secrets-test.db"
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var database: AppDatabase

    private val device = DeviceEntity(
        name = "PC",
        macAddress = "AA:BB:CC:DD:EE:FF",
        shutdownPassword = "duz-metin-parola",
        sshPrivateKey = "duz-metin-anahtar",
        sshKeyPassphrase = "duz-metin-ifade",
        tvClientKey = "duz-metin-tv"
    )

    @Before
    fun open() {
        context.deleteDatabase(dbName)
        database = Room.databaseBuilder(context, AppDatabase::class.java, dbName).build()
    }

    @After
    fun close() {
        database.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun secretsAreEncryptedAtRestAndReadableThroughTheDao() = runBlocking {
        val id = database.deviceDao().insertDevice(device)

        assertStoredEncrypted(id)
        assertEquals(device.copy(id = id), database.deviceDao().getDeviceById(id))
        assertEquals(listOf(device.copy(id = id)), database.deviceDao().getAllDevices().first())
    }

    @Test
    fun plainSecretsFromOlderVersionsAreEncryptedAndLeaveNoTrace() = runBlocking {
        val id = database.roomDeviceDao().insertDevice(device)

        database.encryptExistingSecrets()

        assertStoredEncrypted(id)
        assertEquals(device.copy(id = id), database.deviceDao().getDeviceById(id))
        val file = context.getDatabasePath(dbName)
        listOf(file, java.io.File(file.path + "-wal")).filter { it.exists() }.forEach {
            assertFalse(it.name, String(it.readBytes(), Charsets.ISO_8859_1).contains("duz-metin"))
        }
    }

    private suspend fun assertStoredEncrypted(id: Long) {
        val stored = requireNotNull(database.roomDeviceDao().getDeviceById(id))
        listOf(stored.shutdownPassword, stored.sshPrivateKey, stored.sshKeyPassphrase, stored.tvClientKey).forEach {
            assertTrue(SecretCipher.isEncrypted(it))
        }
    }
}
