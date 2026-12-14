package io.github.kindlespen

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

class MainActivity : Activity() {
    private var bridge: HidForegroundService? = null
    private var bound = false
    private var resumed = false
    private var state = HidForegroundService.State()
    private var renderedDevices: HidKeyboardManager.State? = null
    private val spenController by lazy(LazyThreadSafetyMode.NONE) {
        SPenController(createSPenButtonSource(this), { bridge?.sendPage(it) }) { status ->
            spenStatus.text = getString(R.string.spen_status, status.label)
        }
    }
    private val observer: (HidForegroundService.State) -> Unit = { next ->
        val runningChanged = state.running != next.running
        if (state.hid.host?.address != next.hid.host?.address || state.hid.link != next.hid.link) {
            spenController.cancelGesture()
        }
        state = next
        if (runningChanged) {
            if (next.running && resumed) spenController.start()
            if (!next.running) spenController.stop()
        }
        render()
    }
    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            bridge = (binder as HidForegroundService.LocalBinder).service
            bridge?.observe(observer)
            if (resumed) refreshBridge()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            bridge = null
            observer(HidForegroundService.State())
        }
    }

    private lateinit var dashboard: ScrollView
    private lateinit var blackScreen: View
    private lateinit var hidStatus: TextView
    private lateinit var kindleStatus: TextView
    private lateinit var spenStatus: TextView
    private lateinit var message: TextView
    private lateinit var deviceList: LinearLayout
    private lateinit var start: Button
    private lateinit var stop: Button
    private lateinit var discover: Button
    private lateinit var previous: Button
    private lateinit var next: Button
    private lateinit var reading: Button
    private var readingMode = false
    private var originalBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    private var readingBackCallback: OnBackInvokedCallback? = null

    @Suppress("DEPRECATION") // Explicit edge-to-edge is still needed on Android 11–14.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = buildUi()
        if (Build.VERSION.SDK_INT >= 30) {
            if (Build.VERSION.SDK_INT < 35) window.setDecorFitsSystemWindows(false)
            dashboard.setOnApplyWindowInsetsListener { view, insets ->
                val system = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(system.left, system.top, system.right, system.bottom)
                insets
            }
        }
        setContentView(root)
        render()
        if (savedInstanceState?.getBoolean(READING_STATE) == true) setReadingMode(true)
        else applySystemBars()
    }

    override fun onStart() {
        super.onStart()
        bound = bindService(bridgeIntent(), serviceConnection, Context.BIND_AUTO_CREATE)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        refreshBridge()
    }

    override fun onPause() {
        resumed = false
        spenController.stop()
        super.onPause()
    }

    override fun onStop() {
        bridge?.removeObserver(observer)
        bridge = null
        if (bound) {
            unbindService(serviceConnection)
            bound = false
        }
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(READING_STATE, readingMode)
        super.onSaveInstanceState(outState)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applySystemBars()
    }

    @SuppressLint("GestureBackNavigation") // The window dispatcher handles gestures on API 33+.
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (readingMode) setReadingMode(false) else super.onBackPressed()
    }

    override fun onDestroy() {
        if (readingMode) setReadingMode(false)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            CONNECT_REQUEST -> if (granted) startOrRefresh() else toast(R.string.nearby_required)
            ADVERTISE_REQUEST -> if (granted) requestDiscoverable() else toast(R.string.discover_permission)
        }
    }

    private fun buildUi(): FrameLayout {
        val root = FrameLayout(this).apply { setBackgroundColor(SURFACE) }
        dashboard = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        dashboard.addView(content)
        root.addView(dashboard, FrameLayout.LayoutParams(-1, -1))

        content.addView(label(27f, R.string.app_name, bold = true))
        hidStatus = label()
        kindleStatus = label()
        spenStatus = label().apply { text = getString(R.string.spen_status, SPenStatus.IDLE.label) }
        listOf(hidStatus, kindleStatus, spenStatus).forEach {
            it.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            content.addView(it)
        }
        message = label().apply {
            setTextColor(Color.rgb(133, 50, 28))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        content.addView(message)

        start = button(R.string.start_bridge, ::onStartClicked)
        stop = button(R.string.stop_bridge) { bridge?.stopBridge() }
        content.addView(buttonRow(start, stop))

        content.addView(sectionTitle(R.string.paired_devices))
        content.addView(button(R.string.bluetooth_settings) { openBluetoothSettings() })
        discover = button(R.string.discoverable, ::onDiscoverClicked)
        content.addView(discover)
        deviceList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(deviceList)

        content.addView(sectionTitle(R.string.test_title))
        previous = button(R.string.test_previous) { bridge?.sendPage(PageDirection.PREVIOUS) }
        next = button(R.string.test_next) { bridge?.sendPage(PageDirection.NEXT) }
        content.addView(buttonRow(previous, next))

        reading = button(R.string.enter_reading) { setReadingMode(true) }.apply {
            backgroundTintList = ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(Color.rgb(185, 194, 188), Color.rgb(40, 88, 75)),
            )
            setTextColor(Color.WHITE)
        }
        content.addView(reading, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

        val screen = ReadingScreen(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isFocusable = true
            contentDescription = getString(R.string.reading_description)
            setOnClickListener { setReadingMode(false) }
            val hint = label(13f, R.string.exit_reading).apply {
                setTextColor(Color.rgb(40, 40, 40))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                gravity = Gravity.CENTER
            }
            addView(hint, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        }
        blackScreen = screen
        root.addView(screen, FrameLayout.LayoutParams(-1, -1))
        return root
    }

    private fun render() {
        val hid = state.hid
        hidStatus.text = getString(R.string.hid_status, hid.registration.label)
        val link = hid.host?.let { getString(R.string.named_link, hid.link.label, it.name) } ?: hid.link.label
        kindleStatus.text = getString(R.string.kindle_status, link)
        val detail = state.serviceError ?: hid.message
        message.text = detail
        message.visibility = if (detail == null) View.GONE else View.VISIBLE
        start.setText(if (state.running) R.string.refresh_bridge else R.string.start_bridge)
        stop.visibility = if (state.running) View.VISIBLE else View.GONE
        discover.isEnabled = hid.registration == HidKeyboardManager.Registration.READY
        val connected = hid.link == HidKeyboardManager.Link.CONNECTED
        previous.isEnabled = connected
        next.isEnabled = connected
        reading.isEnabled = state.running

        val devices = hid.copy(message = null)
        if (renderedDevices != devices) {
            renderedDevices = devices
            renderDevices(devices)
        }
    }

    private fun renderDevices(hid: HidKeyboardManager.State) {
        deviceList.removeAllViews()
        val active = hid.host
        val peers = if (active != null && hid.bonded.none { it.address == active.address }) {
            hid.bonded + active
        } else {
            hid.bonded
        }
        if (peers.isEmpty()) deviceList.addView(label(resource = R.string.no_bonded_devices))
        peers.forEach { peer ->
            val selected = active?.address == peer.address
            val title = if (!selected) R.string.connect_device else when (hid.link) {
                HidKeyboardManager.Link.CONNECTING -> R.string.connecting_device
                HidKeyboardManager.Link.DISCONNECTING -> R.string.disconnecting_device
                else -> R.string.disconnect_device
            }
            deviceList.addView(button(title) { bridge?.toggleConnection(peer.address) }.apply {
                text = getString(title, peer.name)
                if (peer.name != peer.address) contentDescription = "$text · ${peer.address}"
                isEnabled = hid.registration == HidKeyboardManager.Registration.READY &&
                    (active == null || selected && hid.link != HidKeyboardManager.Link.DISCONNECTING)
            })
        }
    }

    private fun onStartClicked() {
        if (Build.VERSION.SDK_INT >= 31 && !hasBluetoothConnectPermission()) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), CONNECT_REQUEST)
        } else {
            startOrRefresh()
        }
    }

    private fun refreshBridge() {
        val service = bridge ?: return
        service.refresh()
        if (resumed && state.running) spenController.start()
    }

    private fun startOrRefresh() {
        try {
            if (state.running) refreshBridge() else startForegroundService(bridgeIntent())
        } catch (_: IllegalStateException) {
            toast(R.string.foreground_failed)
            return
        } catch (_: SecurityException) {
            toast(R.string.nearby_required)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean(NOTIFICATION_ASKED, false)
        ) {
            getPreferences(MODE_PRIVATE).edit().putBoolean(NOTIFICATION_ASKED, true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_REQUEST)
        }
    }

    private fun onDiscoverClicked() {
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE), ADVERTISE_REQUEST)
        } else {
            requestDiscoverable()
        }
    }

    private fun requestDiscoverable() {
        openSystemActivity(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
            putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120)
        })
    }

    private fun openBluetoothSettings() = openSystemActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))

    private fun openSystemActivity(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            toast(R.string.settings_unavailable)
        } catch (_: SecurityException) {
            toast(R.string.settings_unavailable)
        }
    }

    private fun setReadingMode(enabled: Boolean) {
        if (readingMode == enabled) return
        readingMode = enabled
        if (enabled) {
            originalBrightness = window.attributes.screenBrightness
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        window.attributes = window.attributes.apply {
            screenBrightness = if (enabled) 0.01f else originalBrightness
        }
        dashboard.visibility = if (enabled) View.GONE else View.VISIBLE
        blackScreen.visibility = if (enabled) View.VISIBLE else View.GONE
        if (Build.VERSION.SDK_INT >= 33) {
            if (enabled) {
                val callback = OnBackInvokedCallback { setReadingMode(false) }
                readingBackCallback = callback
                onBackInvokedDispatcher.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback,
                )
            } else {
                readingBackCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
                readingBackCallback = null
            }
        }
        applySystemBars()
    }

    @Suppress("DEPRECATION")
    private fun applySystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.apply {
                val appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                setSystemBarsAppearance(if (readingMode) 0 else appearance, appearance)
                if (readingMode) {
                    systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsets.Type.systemBars())
                } else {
                    systemBarsBehavior = if (Build.VERSION.SDK_INT >= 31) {
                        WindowInsetsController.BEHAVIOR_DEFAULT
                    } else {
                        WindowInsetsController.BEHAVIOR_SHOW_BARS_BY_SWIPE
                    }
                    show(WindowInsets.Type.systemBars())
                }
            }
        } else {
            window.decorView.systemUiVisibility = if (readingMode) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else {
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
        }
    }

    private fun bridgeIntent() = Intent(this, HidForegroundService::class.java)

    private fun label(size: Float = 16f, resource: Int = 0, bold: Boolean = false) = TextView(this).apply {
        textSize = size
        setTextColor(INK)
        setPadding(0, dp(5), 0, dp(5))
        if (resource != 0) setText(resource)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun sectionTitle(resource: Int) = label(18f, resource, bold = true).apply {
        setPadding(0, dp(18), 0, dp(4))
        isAccessibilityHeading = true
    }

    private fun button(resource: Int, click: () -> Unit) = Button(this).apply {
        setText(resource)
        isAllCaps = false
        minHeight = dp(48)
        setOnClickListener { click() }
    }

    private fun buttonRow(vararg buttons: Button) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        buttons.forEach { button -> addView(button, LinearLayout.LayoutParams(0, -2, 1f)) }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun toast(resource: Int) = Toast.makeText(this, resource, Toast.LENGTH_LONG).show()

    private class ReadingScreen(context: Context) : FrameLayout(context) {
        private val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTapEvent(e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
                return true
            }
        })

        @SuppressLint("ClickableViewAccessibility") // The double-tap listener calls performClick().
        override fun onTouchEvent(event: MotionEvent): Boolean {
            detector.onTouchEvent(event)
            return true
        }

        override fun performClick(): Boolean = super.performClick()
    }

    private companion object {
        val SURFACE = Color.rgb(247, 247, 242)
        val INK = Color.rgb(29, 42, 36)
        const val READING_STATE = "reading_mode"
        const val NOTIFICATION_ASKED = "notification_asked"
        const val CONNECT_REQUEST = 101
        const val ADVERTISE_REQUEST = 102
        const val NOTIFICATION_REQUEST = 103
    }
}
