package com.mai.wol.network

import android.content.Context
import com.mai.wol.automation.WakeWatchService
import com.mai.wol.data.AppDatabase
import com.mai.wol.data.DeviceDao
import com.mai.wol.data.DeviceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** The one way to wake a saved device, from every screen, widget, alarm and shortcut. */
object DeviceWaker {

    /** Long enough for an SSH sign-in over mobile data. Without a relay the wake is over much sooner. */
    const val TIMEOUT_MS = 30_000L
    const val WAKE_LOCK_MS = 35_000L

    /** [watch] false: the caller waits for the computer itself, so no notification is needed. */
    suspend fun wake(
        context: Context,
        device: DeviceEntity,
        packetCount: Int,
        watch: Boolean = true
    ): Result<Unit> {
        val result = send(context, device, packetCount)
        if (watch && result.isSuccess) WakeWatchService.start(context, device)
        return result
    }

    private suspend fun send(context: Context, device: DeviceEntity, packetCount: Int): Result<Unit> {
        val isAtHome = WakeDiagnostics.isPhoneOnSameNetwork(context, device)
        if (device.relayDeviceId == 0L || isAtHome) {
            return sendDirect(device, packetCount, waitForAll = !isAtHome)
        }
        // The packet costs nothing, and a saved WAN address may still work. Only the relay gives a real answer.
        return coroutineScope {
            val direct = async { sendDirect(device, packetCount) }
            val relayed = wakeThroughRelay(AppDatabase.getDatabase(context).deviceDao(), device, packetCount)
            direct.await()
            relayed
        }
    }

    suspend fun wakeThroughRelay(dao: DeviceDao, device: DeviceEntity, packetCount: Int): Result<Unit> =
        withContext(Dispatchers.IO) {
            val relay = dao.getDeviceById(device.relayDeviceId)
                ?: return@withContext Result.failure(Exception("Aracı cihaz bulunamadı. Cihazı düzenleyip yeniden seçin."))
            var learnedKey: String? = null
            val result = ShutdownManager.wakeFrom(relay, device, packetCount) { learnedKey = it }
            learnedKey?.let { dao.saveSshHostKeyIfMissing(relay.id, it) }
            result.fold(
                onSuccess = { Result.success(Unit) },
                onFailure = { Result.failure(Exception("${relay.name}: ${it.message}")) }
            )
        }

    private suspend fun sendDirect(device: DeviceEntity, packetCount: Int, waitForAll: Boolean = true): Result<Unit> =
        WolManager.sendMagicPacket(
            macAddress = device.macAddress,
            ipAddress = device.ipAddress,
            localIp = device.localIp,
            port = device.port,
            secureOnPassword = device.secureOnPassword,
            packetCount = packetCount,
            waitForAll = waitForAll
        )
}
