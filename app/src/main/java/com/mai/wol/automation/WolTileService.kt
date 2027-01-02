package com.mai.wol.automation

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.PowerManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.annotation.RequiresApi
import com.mai.wol.MainActivity
import com.mai.wol.R
import com.mai.wol.WidgetUnlockActivity
import com.mai.wol.data.AppDatabase
import com.mai.wol.data.DeviceEntity
import com.mai.wol.data.SavedOrder
import com.mai.wol.network.DeviceWaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@RequiresApi(Build.VERSION_CODES.N)
class WolTileService : TileService() {

    // Not tied to the panel: closing it must not stop a packet that is on its way.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var isSending = false

    override fun onStartListening() {
        super.onStartListening()
        if (isSending) return
        scope.launch {
            val device = loadTarget()
            if (!isSending) showTile(Tile.STATE_INACTIVE, device?.name ?: getString(R.string.app_name))
        }
    }

    override fun onClick() {
        super.onClick()
        if (isSending) return
        val prefs = getSharedPreferences("wol_settings", Context.MODE_PRIVATE)
        val isLocked = prefs.getBoolean("app_lock_enabled", false) && prefs.getBoolean("lock_tile_enabled", false)

        isSending = true
        val currentName = qsTile?.label?.toString() ?: getString(R.string.app_name)
        // Answer the tap before any work starts.
        if (!isLocked) showTile(Tile.STATE_ACTIVE, currentName, getString(R.string.tile_sending))

        scope.launch {
            var name = currentName
            try {
                val device = loadTarget()
                if (device == null) {
                    Toast.makeText(applicationContext, getString(R.string.no_devices_yet), Toast.LENGTH_SHORT).show()
                    launchAndCollapse(
                        Intent(applicationContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    return@launch
                }
                name = device.name
                if (isLocked) {
                    launchAndCollapse(
                        Intent(applicationContext, WidgetUnlockActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            .putExtra("device_id", device.id)
                    )
                    return@launch
                }

                val packetCount = prefs.getInt("packet_count", 3)
                val result = send(device, packetCount)
                if (result.isSuccess) {
                    showTile(Tile.STATE_ACTIVE, name, getString(R.string.tile_sent))
                } else {
                    showTile(Tile.STATE_INACTIVE, name, getString(R.string.tile_failed))
                }
                val message = result.fold(
                    onSuccess = { getString(R.string.packet_sent_success, name, packetCount) },
                    onFailure = { getString(R.string.packet_sent_error, it.localizedMessage ?: "") }
                )
                Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
                delay(RESULT_VISIBLE_MS)
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                isSending = false
                showTile(Tile.STATE_INACTIVE, name)
            }
        }
    }

    private suspend fun send(device: DeviceEntity, packetCount: Int): Result<Unit> = withContext(Dispatchers.IO) {
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MaiWoL:TileWakeLock")
        try {
            wakeLock?.acquire(DeviceWaker.WAKE_LOCK_MS)
            withTimeoutOrNull(DeviceWaker.TIMEOUT_MS) { DeviceWaker.wake(applicationContext, device, packetCount) }
                ?: Result.failure(Exception(getString(R.string.tile_failed)))
        } finally {
            if (wakeLock?.isHeld == true) runCatching { wakeLock.release() }
        }
    }

    /** The chosen device, or the first one in the app's own order. */
    private suspend fun loadTarget(): DeviceEntity? = withContext(Dispatchers.IO) {
        val prefs = getSharedPreferences("wol_settings", Context.MODE_PRIVATE)
        val dao = AppDatabase.getDatabase(applicationContext).deviceDao()
        val chosenId = prefs.getLong("tile_device_id", -1L)
        val chosen = if (chosenId != -1L) dao.getDeviceForWake(chosenId) else null
        chosen ?: SavedOrder.sort(
            dao.getDevicesForWake(),
            SavedOrder.parse(prefs.getString(SavedOrder.DEVICES, null))
        ) { it.id }.firstOrNull()
    }

    private fun showTile(state: Int, name: String, status: String? = null) {
        val tile = qsTile ?: return
        tile.state = state
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.label = name
            tile.subtitle = status
        } else {
            tile.label = status ?: name
        }
        tile.icon = Icon.createWithResource(applicationContext, R.drawable.ic_launcher_foreground)
        // The panel may already be gone.
        runCatching { tile.updateTile() }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun launchAndCollapse(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                applicationContext,
                intent.component.hashCode(),
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        private const val RESULT_VISIBLE_MS = 2000L

        fun requestUpdate(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    requestListeningState(context, ComponentName(context, WolTileService::class.java))
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }
}