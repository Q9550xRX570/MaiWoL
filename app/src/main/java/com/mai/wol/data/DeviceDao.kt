package com.mai.wol.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DeviceDao {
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
        "UPDATE devices SET shutdownPassword = :password, sshPrivateKey = :key, sshKeyPassphrase = :passphrase " +
            "WHERE id = :id AND shutdownPassword = :oldPassword AND sshPrivateKey = :oldKey AND sshKeyPassphrase = :oldPassphrase"
    )
    suspend fun replaceSecrets(
        id: Long,
        oldPassword: String,
        oldKey: String,
        oldPassphrase: String,
        password: String,
        key: String,
        passphrase: String
    )

    @Delete
    suspend fun deleteDevice(device: DeviceEntity)
}