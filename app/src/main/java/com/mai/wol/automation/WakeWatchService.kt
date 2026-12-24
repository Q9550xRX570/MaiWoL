package com.mai.wol.automation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.mai.wol.MainActivity
import com.mai.wol.R
import com.mai.wol.data.AppDatabase
import com.mai.wol.data.DeviceEntity
import com.mai.wol.network.DeviceStatusChecker
import com.mai.wol.network.WakeDiagnostics
import com.mai.wol.network.WakeTestResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Waits for a woken computer to answer and says so in a notification, also when the wake came from a
 * widget, the tile or an alarm. Android lets this kind of service run for three minutes.
 */
class WakeWatchService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val watches = mutableMapOf<Long, Job>()
    private val names = mutableMapOf<Long, String>()

    override fun attachBaseContext(newBase: Context) {
        val language = newBase.getSharedPreferences("wol_settings", Context.MODE_PRIVATE)
            .getString("app_language", "").orEmpty()
        if (language.isEmpty()) {
            super.attachBaseContext(newBase)
            return
        }
        val config = Configuration(newBase.resources.configuration)
        config.setLocale(Locale.forLanguageTag(language))
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannels()
        val deviceId = intent?.getLongExtra(EXTRA_DEVICE_ID, 0L) ?: 0L
        if (deviceId != 0L) names[deviceId] = intent?.getStringExtra(EXTRA_DEVICE_NAME).orEmpty()

        val isForeground = runCatching {
            ServiceCompat.startForeground(
                this,
                WAITING_ID,
                waitingNotification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
                } else {
                    0
                }
            )
        }.isSuccess
        if (deviceId == 0L || (!isForeground && watches.isEmpty())) {
            stopIfIdle()
            return START_NOT_STICKY
        }

        watches.remove(deviceId)?.cancel()
        val watch = scope.launch(start = CoroutineStart.LAZY) { watch(deviceId) }
        watches[deviceId] = watch
        watch.invokeOnCompletion {
            scope.launch {
                if (watches[deviceId] === watch) {
                    watches.remove(deviceId)
                    names.remove(deviceId)
                    stopIfIdle()
                }
            }
        }
        watch.start()
        return START_NOT_STICKY
    }

    private suspend fun watch(deviceId: Long) {
        val device = AppDatabase.getDatabase(this).deviceDao().getDeviceForWake(deviceId) ?: return
        val result = WakeDiagnostics.runWakeTest(
            isUp = { DeviceStatusChecker.checkStatus(this, device).status.answered },
            send = { Result.success(Unit) },
            timeoutMs = WATCH_MS
        )
        val text = when (result) {
            is WakeTestResult.Woke -> getString(R.string.wake_watch_on, result.seconds)
            WakeTestResult.AlreadyOn -> getString(R.string.wake_watch_already_on)
            else -> getString(R.string.wake_watch_no_answer)
        }
        val notification = baseNotification(RESULT_CHANNEL)
            .setContentTitle(device.name)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        notificationManager().notify("wake_$deviceId", RESULT_ID, notification)
    }

    private fun stopIfIdle() {
        if (watches.isNotEmpty()) {
            notificationManager().notify(WAITING_ID, waitingNotification())
            return
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // The watch ends before the system limit. These only matter if the phone slept in between.
    override fun onTimeout(startId: Int) = giveUp()
    override fun onTimeout(startId: Int, fgsType: Int) = giveUp()

    private fun giveUp() {
        scope.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun waitingNotification(): Notification =
        baseNotification(WAITING_CHANNEL)
            .setContentTitle(getString(R.string.wake_watch_waiting))
            .setContentText(names.values.filter { it.isNotBlank() }.joinToString(", "))
            .setOngoing(true)
            .setProgress(0, 0, true)
            .build()

    private fun baseNotification(channel: String): NotificationCompat.Builder {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(openApp)
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        notificationManager().createNotificationChannel(
            NotificationChannel(WAITING_CHANNEL, getString(R.string.wake_watch_waiting), NotificationManager.IMPORTANCE_LOW)
        )
        notificationManager().createNotificationChannel(
            NotificationChannel(RESULT_CHANNEL, getString(R.string.wake_watch_title), NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun notificationManager() = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    companion object {
        const val PREF_ENABLED = "notify_when_on"
        private const val EXTRA_DEVICE_ID = "device_id"
        private const val EXTRA_DEVICE_NAME = "device_name"
        private const val WAITING_CHANNEL = "wake_watch_waiting"
        private const val RESULT_CHANNEL = "wake_watch_result"
        private const val WAITING_ID = 4100
        private const val RESULT_ID = 4101
        private const val WATCH_MS = 150_000L

        /** Does nothing when the setting is off or when this phone could not see the computer answer. */
        suspend fun start(context: Context, device: DeviceEntity) {
            val prefs = context.getSharedPreferences("wol_settings", Context.MODE_PRIVATE)
            if (device.id == 0L || !prefs.getBoolean(PREF_ENABLED, false)) return
            if (!WakeDiagnostics.canPhoneSee(context, device)) return
            // Android can refuse this in the background, for example after an automation intent.
            runCatching { ContextCompat.startForegroundService(context, intent(context, device)) }
        }

        internal fun intent(context: Context, device: DeviceEntity): Intent =
            Intent(context, WakeWatchService::class.java)
                .putExtra(EXTRA_DEVICE_ID, device.id)
                .putExtra(EXTRA_DEVICE_NAME, device.name)
    }
}
