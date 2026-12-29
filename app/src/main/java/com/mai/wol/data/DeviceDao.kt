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
    suspend fun insertDevice(device: DeviceEntity): Long
    suspend fun updateDevice(device: DeviceEntity)
    suspend fun deleteDevice(device: DeviceEntity)
    suspend fun saveSshHostKeyIfMissing(id: Long, hostKey: String)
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