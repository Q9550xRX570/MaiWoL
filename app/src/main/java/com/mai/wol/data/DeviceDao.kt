package com.mai.wol.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

interface DeviceDao {
    fun getAllDevices(): Flow<List<DeviceEntity>>
    suspend fun getDeviceById(id: Long): DeviceEntity?

    /**
     * For waking, which needs no secret. Skips the Keystore, so widgets and the tile react sooner. The
     * secrets in the result are still encrypted: never save it back or sign in with it.
     */
    suspend fun getDeviceForWake(id: Long): DeviceEntity?
    suspend fun getDevicesForWake(): List<DeviceEntity>

    suspend fun insertDevice(device: DeviceEntity): Long
    suspend fun updateDevice(device: DeviceEntity)
    suspend fun deleteDevice(device: DeviceEntity)
    suspend fun saveSshHostKeyIfMissing(id: Long, hostKey: String)
    suspend fun setRelay(id: Long, relayId: Long)
    suspend fun clearRelay(relayId: Long)
}

/** Gizli alanları şifreli haliyle görür; doğrudan değil [EncryptedDeviceDao] üzerinden kullanılır. */
@Dao
interface RoomDeviceDao {
    @Query("SELECT * FROM devices ORDER BY name ASC")
    fun getAllDevices(): Flow<List<DeviceEntity>>

    @Query("SELECT * FROM devices ORDER BY name ASC")
    suspend fun getAllDevicesList(): List<DeviceEntity>

    @Query("SELECT * FROM devices WHERE id = :id")
    suspend fun getDeviceById(id: Long): DeviceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDevice(device: DeviceEntity): Long

    @Update
    suspend fun updateDevice(device: DeviceEntity)

    @Query("UPDATE devices SET sshHostKey = :hostKey WHERE id = :id AND sshHostKey = ''")
    suspend fun saveSshHostKeyIfMissing(id: Long, hostKey: String)

    @Query("UPDATE devices SET relayDeviceId = :relayId WHERE id = :id")
    suspend fun setRelay(id: Long, relayId: Long)

    @Query("UPDATE devices SET relayDeviceId = 0 WHERE relayDeviceId = :relayId")
    suspend fun clearRelay(relayId: Long)

    /** Changes the secrets only if nobody saved the device in between. */
    @Query(
        "UPDATE devices SET shutdownPassword = :password, sshPrivateKey = :privateKey, " +
            "sshKeyPassphrase = :passphrase, tvClientKey = :tvKey " +
            "WHERE id = :id AND shutdownPassword = :oldPassword AND sshPrivateKey = :oldPrivateKey " +
            "AND sshKeyPassphrase = :oldPassphrase AND tvClientKey = :oldTvKey"
    )
    suspend fun replaceSecrets(
        id: Long,
        oldPassword: String,
        oldPrivateKey: String,
        oldPassphrase: String,
        oldTvKey: String,
        password: String,
        privateKey: String,
        passphrase: String,
        tvKey: String
    ): Int

    @Delete
    suspend fun deleteDevice(device: DeviceEntity)
}
