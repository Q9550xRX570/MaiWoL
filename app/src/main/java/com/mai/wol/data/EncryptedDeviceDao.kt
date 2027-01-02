package com.mai.wol.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Uygulamanın geri kalanı düz değerlerle çalışır; şifreleme yalnızca veritabanı sınırında yapılır. */
class EncryptedDeviceDao(
    private val dao: RoomDeviceDao,
    private val cipher: SecretCipher
) : DeviceDao {

    override fun getAllDevices(): Flow<List<DeviceEntity>> =
        dao.getAllDevices().map { list -> list.map(::open) }.flowOn(Dispatchers.IO)

    override suspend fun getDeviceById(id: Long): DeviceEntity? = withContext(Dispatchers.IO) {
        dao.getDeviceById(id)?.let(::open)
    }

    override suspend fun getDeviceForWake(id: Long): DeviceEntity? = dao.getDeviceById(id)

    override suspend fun getDevicesForWake(): List<DeviceEntity> = dao.getAllDevicesList()

    override suspend fun insertDevice(device: DeviceEntity): Long = withContext(Dispatchers.IO) {
        dao.insertDevice(seal(device))
    }

    override suspend fun updateDevice(device: DeviceEntity) = withContext(Dispatchers.IO) {
        dao.updateDevice(seal(device))
    }

    override suspend fun deleteDevice(device: DeviceEntity) = dao.deleteDevice(device)

    override suspend fun saveSshHostKeyIfMissing(id: Long, hostKey: String) = dao.saveSshHostKeyIfMissing(id, hostKey)

    override suspend fun setRelay(id: Long, relayId: Long) = dao.setRelay(id, relayId)

    override suspend fun clearRelay(relayId: Long) = dao.clearRelay(relayId)

    /** Eski sürümden kalan düz metin kayıtları şifreler; değişen kayıt sayısını döndürür. */
    suspend fun encryptExistingSecrets(): Int = withContext(Dispatchers.IO) {
        dao.getAllDevicesList().sumOf { old ->
            val new = seal(old)
            if (new == old) 0
            else dao.replaceSecrets(
                id = old.id,
                oldPassword = old.shutdownPassword,
                oldPrivateKey = old.sshPrivateKey,
                oldPassphrase = old.sshKeyPassphrase,
                oldTvKey = old.tvClientKey,
                password = new.shutdownPassword,
                privateKey = new.sshPrivateKey,
                passphrase = new.sshKeyPassphrase,
                tvKey = new.tvClientKey
            )
        }
    }

    private fun seal(device: DeviceEntity) = device.mapSecrets(cipher::encrypt)
    private fun open(device: DeviceEntity) = device.mapSecrets(cipher::decrypt)
}

internal fun DeviceEntity.mapSecrets(transform: (String) -> String) = copy(
    shutdownPassword = transform(shutdownPassword),
    sshPrivateKey = transform(sshPrivateKey),
    sshKeyPassphrase = transform(sshKeyPassphrase),
    tvClientKey = transform(tvClientKey)
)
