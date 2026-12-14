package io.github.kindlespen

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.samsung.android.sdk.penremote.ButtonEvent
import com.samsung.android.sdk.penremote.SpenEventListener
import com.samsung.android.sdk.penremote.SpenRemote
import com.samsung.android.sdk.penremote.SpenUnit
import com.samsung.android.sdk.penremote.SpenUnitManager

internal fun createSPenButtonSource(activity: Activity): SPenButtonSource =
    SamsungSPenButtonSource(activity)

private class SamsungSPenButtonSource(private val activity: Activity) : SPenButtonSource {
    private val handler = Handler(Looper.getMainLooper())
    private var session: Session? = null

    override fun start(onButton: (Boolean, Long) -> Unit, onStatus: (SPenStatus) -> Unit) {
        if (session != null) return
        val next = Session(onButton, onStatus)
        session = next
        next.connect()
    }

    override fun stop() {
        val previous = session
        session = null // Ignore any in-flight Samsung callback from the old registration.
        previous?.close()
    }

    private inner class Session(
        private val onButton: (Boolean, Long) -> Unit,
        private val onStatus: (SPenStatus) -> Unit,
    ) {
        private var remote: SpenRemote? = null
        private var manager: SpenUnitManager? = null
        private var unit: SpenUnit? = null
        private val timeout = Runnable { fail("连接 S Pen 框架超时，请检查隔空操作后刷新。") }

        fun connect() = callSdk {
            val sdk = SpenRemote.getInstance()
            if (!sdk.isFeatureEnabled(SpenRemote.FEATURE_TYPE_BUTTON)) {
                fail("该平板或固件未启用 S Pen 远程按键。")
                return@callSdk
            }

            remote = sdk
            if (sdk.isConnected) sdk.disconnect(activity)
            sdk.setConnectionStateChangeListener { state ->
                handler.post {
                    if (session === this &&
                        (state == SpenRemote.State.DISCONNECTED ||
                            state == SpenRemote.State.DISCONNECTED_BY_UNKNOWN_REASON)
                    ) {
                        fail("S Pen 框架已断开，请检查笔的隔空操作连接并刷新。")
                    }
                }
            }
            onStatus(SPenStatus("正在连接 S Pen 框架…"))
            handler.postDelayed(timeout, 6_000L)
            sdk.connect(activity, object : SpenRemote.ConnectionResultCallback {
                override fun onSuccess(unitManager: SpenUnitManager) {
                    handler.post {
                        if (session === this@Session) callSdk { listen(unitManager) }
                    }
                }

                override fun onFailure(error: Int) {
                    handler.post {
                        if (session === this@Session) fail("S Pen 框架连接失败（$error），请刷新重试。")
                    }
                }
            })
        }

        private fun listen(unitManager: SpenUnitManager) {
            handler.removeCallbacks(timeout)
            val button = unitManager.getUnit(SpenUnit.TYPE_BUTTON)
            if (button == null) {
                fail("S Pen 框架未提供远程按键单元。")
                return
            }
            manager = unitManager
            unit = button
            unitManager.registerSpenEventListener(SpenEventListener { event ->
                val timeMs = SystemClock.uptimeMillis()
                handler.post {
                    if (session === this) callSdk {
                        when (ButtonEvent(event).action) {
                            ButtonEvent.ACTION_DOWN -> onButton(true, timeMs)
                            ButtonEvent.ACTION_UP -> onButton(false, timeMs)
                            else -> Unit
                        }
                    }
                }
            }, button)
            onStatus(SPenStatus.READY)
        }

        private fun fail(message: String) {
            if (session !== this) return
            stop()
            onStatus(SPenStatus(message))
        }

        fun close() {
            handler.removeCallbacks(timeout)
            val button = unit
            if (button != null) {
                runCatching { manager?.unregisterSpenEventListener(button) }
            }
            runCatching { remote?.setConnectionStateChangeListener(null) }
            runCatching { remote?.disconnect(activity) }
        }

        private fun callSdk(action: () -> Unit) {
            try {
                action()
            } catch (error: RuntimeException) {
                Log.w(TAG, "S Pen Remote SDK call failed", error)
                fail("无法访问 S Pen 框架，请检查系统的隔空操作设置。")
            } catch (error: LinkageError) {
                Log.w(TAG, "S Pen Remote SDK is incomplete or incompatible", error)
                fail("S Pen SDK 依赖缺失，或当前固件与该 SDK 不兼容。")
            }
        }
    }

    private companion object {
        const val TAG = "KindleSPen"
    }
}
