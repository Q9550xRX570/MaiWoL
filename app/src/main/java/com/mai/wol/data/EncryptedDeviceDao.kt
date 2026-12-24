package com.mai.wol.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** The app reads and writes plain devices through this DAO. Their SSH secrets are encrypted in the table. */
class EncryptedDeviceDao(
    private val raw: DeviceDao,
    private val secrets: SecretCipher
) : DeviceDao by raw {

    override fun getAllDevices(): Flow<List<DeviceEntity>> =
        raw.getAllDevices().map { devices -> devices.map(::decrypt) }.flowOn(Dispatchers.IO)

    override suspend fun getAllDevicesList(): List<DeviceEntity> = withContext(Dispatchers.IO) {
        raw.getAllDevicesList().map(::decrypt)
    }

    override suspend fun getDeviceById(id: Long): DeviceEntity? = withContext(Dispatchers.IO) {
        raw.getDeviceById(id)?.let(::decrypt)
    }

    /**
     * For waking and status checks, which need no secret. Skips the Keystore, so widgets and the tile
     * react sooner. The secrets in the result are still encrypted: never save it back or sign in with it.
     */
    suspend fun getDeviceForWake(id: Long): DeviceEntity? = raw.getDeviceById(id)

    suspend fun getDevicesForWake(): List<DeviceEntity> = raw.getAllDevicesList()

    override suspend fun insertDevice(device: DeviceEntity): Long = withContext(Dispatchers.IO) {
        raw.insertDevice(encrypt(device))
    }

    override suspend fun updateDevice(device: DeviceEntity) = withContext(Dispatchers.IO) {
        raw.updateDevice(encrypt(device))
    }

    /** Encrypts what versions before 2.3 stored as plain text. Does nothing once that is done. */
    suspend fun encryptStoredSecrets() = withContext(Dispatchers.IO) {
        for (stored in raw.getAllDevicesList()) {
            val encrypted = encrypt(stored)
            if (encrypted == stored) continue
            raw.replaceSecrets(
                id = stored.id,
                oldPassword = stored.shutdownPassword,
                oldKey = stored.sshPrivateKey,
                oldPassphrase = stored.sshKeyPassphrase,
                password = encrypted.shutdownPassword,
                key = encrypted.sshPrivateKey,
                passphrase = encrypted.sshKeyPassphrase
            )
        }
    }

    private fun encrypt(device: DeviceEntity) = device.mapSecrets(secrets::encrypt)
    private fun decrypt(device: DeviceEntity) = device.mapSecrets(secrets::decrypt)

    private inline fun DeviceEntity.mapSecrets(transform: (String) -> String) = copy(
        shutdownPassword = transform(shutdownPassword),
        sshPrivateKey = transform(sshPrivateKey),
        sshKeyPassphrase = transform(sshKeyPassphrase)
    )
}
