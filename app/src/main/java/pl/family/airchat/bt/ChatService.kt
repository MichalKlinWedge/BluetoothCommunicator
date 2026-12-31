package pl.family.airchat.bt

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import pl.family.airchat.App

/** Utrzymuje łączność przy wygaszonym ekranie. */
class ChatService : Service() {
    private val scope = MainScope()
    private val app get() = application as App
    private var wakeLock: PowerManager.WakeLock? = null

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> app.session?.bt?.start()
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> app.session?.bt?.stop()
            }
            app.refreshBluetooth()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("WakelockTimeout") // Zwalniany w onDestroy; działa tylko, gdy użytkownik chce być osiągalny.
    override fun onCreate() {
        super.onCreate()
        registerReceiver(stateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "airchat:link").apply { acquire() }
        scope.launch {
            app.online.collect { if (isForeground) app.notifier.updateService(it.size) }
        }
    }

    private var isForeground = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = app.session
        if (intent?.action == ACTION_STOP || session == null || !hasPermission(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this, Notifier.SERVICE_ID, app.notifier.serviceNotification(app.online.value.size),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } catch (e: Exception) {
            // System może odmówić wznowienia w tle; usługa ruszy po otwarciu aplikacji.
            app.onLog("Usługa nie wystartowała: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        isForeground = true
        session.bt.start()
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        unregisterReceiver(stateReceiver)
        app.session?.bt?.stop()
        wakeLock?.release()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "stop"

        fun hasPermission(context: Context) = Build.VERSION.SDK_INT < 31 ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

        /** Uprawnienia do wyszukiwania i pokazywania telefonu; od Androida 12 to jedno pytanie z CONNECT. */
        val searchPermissions: List<String> =
            if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE)
            else listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

        fun canSearch(context: Context) = searchPermissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

        /** Wywoływać tylko, gdy aplikacja jest na ekranie. */
        fun start(context: Context) {
            if (hasPermission(context)) context.startForegroundService(Intent(context, ChatService::class.java))
        }
    }
}
