package io.github.kindlespen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log

class HidForegroundService : Service() {
    internal data class State(
        val running: Boolean = false,
        val hid: HidKeyboardManager.State = HidKeyboardManager.State(),
        val serviceError: String? = null,
    )

    internal inner class LocalBinder : Binder() {
        val service: HidForegroundService get() = this@HidForegroundService
    }

    private val binder = LocalBinder()
    private val observers = mutableSetOf<(State) -> Unit>()
    private var state = State()
    private var receiverRegistered = false
    private var hid: HidKeyboardManager? = null

    private val bluetoothEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> hid?.refresh()
                BluetoothDevice.ACTION_BOND_STATE_CHANGED,
                BluetoothDevice.ACTION_NAME_CHANGED -> hid?.refreshBonded()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopBridge()
        } else if (state.running) {
            refresh()
        } else {
            startBridge()
        }
        return START_NOT_STICKY
    }

    internal fun observe(observer: (State) -> Unit) {
        observers.add(observer)
        observer(state)
    }

    internal fun removeObserver(observer: (State) -> Unit) {
        observers.remove(observer)
    }

    internal fun refresh() {
        if (!state.running) return
        if (!hasBluetoothConnectPermission()) {
            stopBridge(getString(R.string.nearby_required))
            return
        }
        hid?.refresh()
    }

    internal fun toggleConnection(address: String) {
        if (hasBluetoothConnectPermission()) hid?.toggleConnection(address)
    }

    internal fun sendPage(direction: PageDirection) {
        if (hasBluetoothConnectPermission()) hid?.sendPage(direction)
    }

    internal fun stopBridge(message: String? = null) {
        closeSession()
        stopForeground(STOP_FOREGROUND_REMOVE)
        publish(State(serviceError = message))
        stopSelf()
    }

    override fun onDestroy() {
        observers.clear()
        closeSession()
        super.onDestroy()
    }

    private fun closeSession() {
        hid?.close()
        hid = null
        if (receiverRegistered) {
            unregisterReceiver(bluetoothEvents)
            receiverRegistered = false
        }
    }

    private fun startBridge() {
        if (!hasBluetoothConnectPermission()) {
            stopBridge(getString(R.string.nearby_required))
            return
        }
        try {
            val notification = foregroundNotification()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "Unable to start Bluetooth foreground service", error)
            stopBridge(getString(R.string.foreground_failed))
            return
        }

        hid = HidKeyboardManager(applicationContext) { newHid ->
            publish(state.copy(hid = newHid))
        }

        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply {
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
        }
        // Bluetooth broadcasts can come from the system Bluetooth app rather than the system UID.
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(bluetoothEvents, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(bluetoothEvents, filter)
        }
        receiverRegistered = true
        publish(State(running = true))
        refresh()
    }

    private fun publish(next: State) {
        if (state == next) return
        state = next
        observers.toList().forEach { it(next) }
    }

    private fun foregroundNotification(): Notification {
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, HidForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_keyboard), getString(R.string.stop_bridge), stop,
        ).build()
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(R.drawable.ic_keyboard)
            .setContentIntent(open)
            .addAction(stopAction)
            .setOngoing(true)
            .build()
    }

    private companion object {
        const val TAG = "KindleSPen"
        const val CHANNEL_ID = "bluetooth_bridge"
        const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "io.github.kindlespen.STOP_BRIDGE"
    }
}
