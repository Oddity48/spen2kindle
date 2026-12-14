package io.github.kindlespen

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executor

internal enum class PageDirection { PREVIOUS, NEXT }

internal fun Context.hasBluetoothConnectPermission(): Boolean =
    Build.VERSION.SDK_INT < 31 ||
        checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

// All state and Bluetooth callbacks are confined to the main looper.
@SuppressLint("MissingPermission")
internal class HidKeyboardManager(
    private val context: Context,
    private val onStateChanged: (State) -> Unit,
) {
    data class Peer(val address: String, val name: String)

    enum class Registration(val label: String) {
        IDLE("未启动"), OFF("蓝牙已关闭"), STARTING("注册中"),
        READY("已注册"), UNAVAILABLE("不可用"), LOST("已取消注册"),
        NEED_PERMISSION("需要附近设备权限"),
    }

    enum class Link(val label: String) {
        DISCONNECTED("未连接"), CONNECTING("连接中"),
        CONNECTED("已连接"), DISCONNECTING("断开中"),
    }

    data class State(
        val registration: Registration = Registration.IDLE,
        val link: Link = Link.DISCONNECTED,
        val host: Peer? = null,
        val bonded: List<Peer> = emptyList(),
        val message: String? = null,
    )

    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executor { handler.post(it) }
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var state = State()
    private var profile: BluetoothHidDevice? = null
    private var profileListener: BluetoothProfile.ServiceListener? = null
    private var registrationCallback: BluetoothHidDevice.Callback? = null
    private var bondedDevices = emptyList<BluetoothDevice>()
    private var hostDevice: BluetoothDevice? = null
    private val pendingKeys = ArrayDeque<Byte>()
    private var inputReport = ByteArray(INPUT_SIZE)
    private var ledReport = byteArrayOf(0)
    private var releaseFailures = 0

    private val registrationTimeout = Runnable {
        closeProfile()
        update(state.copy(
            registration = Registration.UNAVAILABLE,
            message = "系统未确认 HID 注册。回到本页重试，或检查平板是否支持 HID Device。",
        ))
    }

    private val linkTimeout = Runnable {
        val device = hostDevice ?: return@Runnable
        val currentState = profile?.getConnectionState(device) ?: BluetoothProfile.STATE_DISCONNECTED
        setLink(device, currentState.toLink())
        if (state.link != Link.CONNECTED) {
            update(state.copy(message = "Kindle 未确认连接。请检查 Kindle 蓝牙状态后重试。"))
        }
    }

    private val releaseKey = object : Runnable {
        override fun run() {
            val device = hostDevice ?: return
            val hid = profile ?: return
            val empty = ByteArray(INPUT_SIZE)
            if (hid.sendReport(device, REPORT_ID, empty)) {
                inputReport = empty
                releaseFailures = 0
                sendNextKey()
            } else if (++releaseFailures < MAX_RELEASE_ATTEMPTS) {
                handler.postDelayed(this, RELEASE_RETRY_MS)
            } else {
                pendingKeys.clear()
                // Preserve the held state so a manual disconnect can attempt release again.
                if (hid.disconnect(device)) {
                    setLink(device, Link.DISCONNECTING)
                    handler.postDelayed(linkTimeout, LINK_TIMEOUT_MS)
                }
                update(state.copy(message = "松键报告发送失败。请重新连接 Kindle。"))
            }
        }
    }

    fun refresh() {
        if (!context.hasBluetoothConnectPermission()) {
            closeProfile()
            bondedDevices = emptyList()
            update(State(registration = Registration.NEED_PERMISSION))
            return
        }
        val bluetooth = adapter
        if (bluetooth == null || !bluetooth.isEnabled) {
            closeProfile()
            bondedDevices = emptyList()
            update(State(
                registration = if (bluetooth == null) Registration.UNAVAILABLE else Registration.OFF,
                message = if (bluetooth == null) "系统没有蓝牙适配器。" else null,
            ))
            return
        }
        refreshBonded()
        val hid = profile
        when {
            hid != null && registrationCallback == null -> register(hid)
            profileListener == null -> requestProfile(bluetooth)
        }
    }

    fun refreshBonded() {
        if (!context.hasBluetoothConnectPermission()) return
        bondedDevices = adapter?.bondedDevices.orEmpty().toList()
        val peers = bondedDevices.map { it.toPeer() }
            .sortedWith(compareBy({ it.name.lowercase() }, { it.address }))
        update(state.copy(bonded = peers, host = hostDevice?.toPeer()))
    }

    fun toggleConnection(address: String) {
        val hid = profile ?: return
        if (state.registration != Registration.READY) return
        val active = hostDevice
        if (active?.address == address && state.link != Link.DISCONNECTING) {
            releaseAndClear(hid)
            if (hid.disconnect(active)) {
                setLink(active, Link.DISCONNECTING)
                handler.postDelayed(linkTimeout, LINK_TIMEOUT_MS)
            } else {
                update(state.copy(message = "系统未接受断开请求，请重试。"))
            }
        } else if (active == null) {
            val selected = bondedDevices.firstOrNull { it.address == address } ?: return
            if (hid.connect(selected)) {
                setLink(selected, Link.CONNECTING)
                handler.postDelayed(linkTimeout, LINK_TIMEOUT_MS)
            } else {
                update(state.copy(message = "Kindle 连接请求失败，请检查配对状态。"))
            }
        }
    }

    fun sendPage(direction: PageDirection) {
        if (state.link != Link.CONNECTED || pendingKeys.size >= MAX_QUEUED_KEYS) return
        pendingKeys.addLast(if (direction == PageDirection.NEXT) NEXT_PAGE_USAGE else PREVIOUS_PAGE_USAGE)
        sendNextKey()
    }

    fun close() {
        closeProfile()
        bondedDevices = emptyList()
        update(State())
    }

    private fun requestProfile(bluetooth: BluetoothAdapter) {
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(id: Int, proxy: BluetoothProfile) {
                if (id != BluetoothProfile.HID_DEVICE || proxy !is BluetoothHidDevice) return
                handler.post {
                    if (profileListener === this) {
                        profile = proxy
                        register(proxy)
                    } else {
                        bluetooth.closeProfileProxy(id, proxy)
                    }
                }
            }

            override fun onServiceDisconnected(id: Int) {
                if (id != BluetoothProfile.HID_DEVICE) return
                handler.post {
                    if (profileListener !== this) return@post
                    closeProfile()
                    update(state.copy(
                        registration = Registration.LOST,
                        message = "系统 HID 服务已断开，请刷新连接。",
                    ))
                }
            }
        }
        profileListener = listener
        update(state.copy(registration = Registration.STARTING, message = null))
        if (bluetooth.getProfileProxy(context, listener, BluetoothProfile.HID_DEVICE)) {
            handler.postDelayed(registrationTimeout, REGISTER_TIMEOUT_MS)
        } else {
            profileListener = null
            update(state.copy(
                registration = Registration.UNAVAILABLE,
                message = "该系统未提供 Bluetooth HID Device 服务。",
            ))
        }
    }

    private fun register(hid: BluetoothHidDevice) {
        val callback = object : BluetoothHidDevice.Callback() {
            override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                if (registrationCallback !== this) return
                handler.removeCallbacks(registrationTimeout)
                if (registered) {
                    update(state.copy(registration = Registration.READY, message = null))
                    hid.connectedDevices.firstOrNull()?.let { setLink(it, Link.CONNECTED) }
                } else {
                    registrationCallback = null
                    setLink(null, Link.DISCONNECTED)
                    update(state.copy(
                        registration = Registration.LOST,
                        message = "系统已撤销 HID 注册。保持应用可见，并点击刷新连接。",
                    ))
                }
            }

            override fun onConnectionStateChanged(device: BluetoothDevice, newState: Int) {
                if (registrationCallback !== this || state.registration != Registration.READY) return
                if (hostDevice != null && hostDevice != device) {
                    if (newState == BluetoothProfile.STATE_CONNECTED) hid.disconnect(device)
                    return
                }
                setLink(device, newState.toLink())
            }

            override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
                if (registrationCallback !== this) return
                val report = when (type) {
                    BluetoothHidDevice.REPORT_TYPE_INPUT -> inputReport
                    BluetoothHidDevice.REPORT_TYPE_OUTPUT -> ledReport
                    else -> null
                }
                if (id.toInt() != REPORT_ID || report == null) {
                    hid.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID)
                } else {
                    val reply = if (bufferSize in 1 until report.size) report.copyOf(bufferSize) else report
                    hid.replyReport(device, type, id, reply)
                }
            }

            override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
                if (registrationCallback !== this) return
                val error = when {
                    id.toInt() != REPORT_ID || type != BluetoothHidDevice.REPORT_TYPE_OUTPUT ->
                        BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID
                    data.size != 1 -> BluetoothHidDevice.ERROR_RSP_INVALID_PARAM
                    else -> {
                        ledReport = byteArrayOf((data[0].toInt() and 0x1f).toByte())
                        BluetoothHidDevice.ERROR_RSP_SUCCESS
                    }
                }
                hid.reportError(device, error)
            }

            override fun onInterruptData(device: BluetoothDevice, reportId: Byte, data: ByteArray) {
                if (registrationCallback === this && reportId.toInt() == REPORT_ID && data.size == 1) {
                    ledReport = byteArrayOf((data[0].toInt() and 0x1f).toByte())
                }
            }

            // Both protocols use keyboard ID 1 and the same eight-byte payload.
            override fun onVirtualCableUnplug(device: BluetoothDevice?) {
                if (registrationCallback === this && (device == null || device == hostDevice)) {
                    setLink(null, Link.DISCONNECTED)
                }
            }
        }
        registrationCallback = callback
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "Kindle Page Turner", "Bluetooth HID Keyboard", "Kindle S Pen",
            BluetoothHidDevice.SUBCLASS1_KEYBOARD, KEYBOARD_DESCRIPTOR,
        )
        handler.removeCallbacks(registrationTimeout)
        update(state.copy(registration = Registration.STARTING, message = null))
        if (hid.registerApp(sdp, null, null, executor, callback)) {
            handler.postDelayed(registrationTimeout, REGISTER_TIMEOUT_MS)
        } else {
            registrationCallback = null
            update(state.copy(
                registration = Registration.UNAVAILABLE,
                message = "系统拒绝 HID 注册。请关闭占用 HID 的应用，再保持本页可见重试。",
            ))
        }
    }

    private fun sendNextKey() {
        val device = hostDevice ?: return
        val hid = profile ?: return
        if (state.link != Link.CONNECTED || inputReport[2] != 0.toByte()) return
        val usage = pendingKeys.removeFirstOrNull() ?: return
        val keyDown = ByteArray(INPUT_SIZE).apply { this[2] = usage }
        if (hid.sendReport(device, REPORT_ID, keyDown)) {
            inputReport = keyDown
            releaseFailures = 0
            handler.postDelayed(releaseKey, PRESS_MS)
            if (state.message != null) update(state.copy(message = null))
        } else {
            pendingKeys.clear()
            update(state.copy(message = "翻页按键发送失败，请检查 Kindle 连接。"))
        }
    }

    private fun setLink(device: BluetoothDevice?, link: Link) {
        val nextHost = if (link == Link.DISCONNECTED) null else device
        if (hostDevice != nextHost || state.link != link) {
            handler.removeCallbacks(linkTimeout)
            if (link != Link.CONNECTED || hostDevice != nextHost) {
                handler.removeCallbacks(releaseKey)
                pendingKeys.clear()
                inputReport = ByteArray(INPUT_SIZE)
                ledReport = byteArrayOf(0)
            }
            hostDevice = nextHost
            update(state.copy(link = link, host = nextHost?.toPeer(), message = null))
        }
    }

    private fun releaseAndClear(hid: BluetoothHidDevice?) {
        pendingKeys.clear()
        val device = hostDevice ?: return
        if (inputReport[2] != 0.toByte() && hid?.sendReport(device, REPORT_ID, ByteArray(INPUT_SIZE)) == true) {
            handler.removeCallbacks(releaseKey)
            inputReport = ByteArray(INPUT_SIZE)
        }
    }

    private fun closeProfile() {
        handler.removeCallbacks(registrationTimeout)
        handler.removeCallbacks(linkTimeout)
        handler.removeCallbacks(releaseKey)
        val hid = profile
        val canUnregister = registrationCallback != null
        registrationCallback = null
        profileListener = null
        profile = null
        if (context.hasBluetoothConnectPermission()) {
            releaseAndClear(hid)
            if (canUnregister) hid?.unregisterApp()
        }
        if (hid != null) adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid)
        setLink(null, Link.DISCONNECTED)
    }

    private fun update(next: State) {
        if (next == state) return
        state = next
        onStateChanged(next)
    }

    private fun BluetoothDevice.toPeer() = Peer(address, name?.takeIf { it.isNotBlank() } ?: address)

    private fun Int.toLink() = when (this) {
        BluetoothProfile.STATE_CONNECTING -> Link.CONNECTING
        BluetoothProfile.STATE_CONNECTED -> Link.CONNECTED
        BluetoothProfile.STATE_DISCONNECTING -> Link.DISCONNECTING
        else -> Link.DISCONNECTED
    }

    private companion object {
        const val PAGE_UP: Byte = 0x4B
        const val PAGE_DOWN: Byte = 0x4E
        const val RIGHT_ARROW: Byte = 0x4F
        const val LEFT_ARROW: Byte = 0x50
        const val PREVIOUS_PAGE_USAGE = PAGE_UP // 或 LEFT_ARROW
        const val NEXT_PAGE_USAGE = PAGE_DOWN // 或 RIGHT_ARROW

        const val REPORT_ID = 1
        const val INPUT_SIZE = 8
        const val PRESS_MS = 50L
        const val RELEASE_RETRY_MS = 25L
        const val MAX_RELEASE_ATTEMPTS = 3
        const val MAX_QUEUED_KEYS = 8
        const val REGISTER_TIMEOUT_MS = 6_000L
        const val LINK_TIMEOUT_MS = 15_000L

        val KEYBOARD_DESCRIPTOR = byteArrayOf(
            0x05, 0x01,               // Usage Page (Generic Desktop)
            0x09, 0x06,               // Usage (Keyboard)
            0xA1.toByte(), 0x01,      // Collection (Application)
            0x85.toByte(), REPORT_ID.toByte(),
            0x05, 0x07,               // Usage Page (Keyboard/Keypad)
            0x19, 0xE0.toByte(),     // Usage Minimum (Left Control)
            0x29, 0xE7.toByte(),     // Usage Maximum (Right GUI)
            0x15, 0x00, 0x25, 0x01,  // Logical range 0..1
            0x75, 0x01, 0x95.toByte(), 0x08,
            0x81.toByte(), 0x02,     // Input: 8 modifier bits (Data, Variable, Absolute)
            0x75, 0x08, 0x95.toByte(), 0x01,
            0x81.toByte(), 0x01,     // Input: 1 reserved byte (Constant)
            0x05, 0x08,               // Usage Page (LEDs)
            0x19, 0x01, 0x29, 0x05,  // Num Lock through Kana
            0x75, 0x01, 0x95.toByte(), 0x05,
            0x91.toByte(), 0x02,     // Output: 5 LED bits (Data, Variable, Absolute)
            0x75, 0x03, 0x95.toByte(), 0x01,
            0x91.toByte(), 0x01,     // Output: 3 padding bits
            0x05, 0x07,               // Usage Page (Keyboard/Keypad)
            0x19, 0x00, 0x29, 0x65,  // Usage range 0..0x65
            0x15, 0x00, 0x25, 0x65,  // Logical range 0..0x65
            0x75, 0x08, 0x95.toByte(), 0x06,
            0x81.toByte(), 0x00,     // Input: 6 key usages (Data, Array, Absolute)
            0xC0.toByte(),           // End Collection
        )
    }
}
