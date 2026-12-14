package io.github.kindlespen

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

internal data class SPenStatus(val label: String, val listening: Boolean = false) {
    companion object {
        val IDLE = SPenStatus("未启动")
        val MISSING_SDK = SPenStatus("未导入三星 S Pen Remote SDK")
        val READY = SPenStatus("已连接三星框架 · 监听按键", listening = true)
    }
}

internal interface SPenButtonSource {
    /** A running or pending source ignores repeated start calls. Callbacks use the main looper. */
    fun start(onButton: (pressed: Boolean, timeMs: Long) -> Unit, onStatus: (SPenStatus) -> Unit)
    fun stop()
}

internal class SPenController(
    private val source: SPenButtonSource,
    private val onPage: (PageDirection) -> Unit,
    private val onStatus: (SPenStatus) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var listening = false
    private var downAt: Long? = null
    private var pendingClickAt: Long? = null
    private var lastAcceptedClickAt: Long? = null
    private val emitSingle = Runnable {
        pendingClickAt = null
        onPage(PageDirection.NEXT)
    }

    fun start() {
        source.start(::onButton) { status ->
            listening = status.listening
            if (!listening) cancelGesture()
            onStatus(status)
        }
    }

    fun stop() {
        listening = false
        cancelGesture()
        source.stop()
        onStatus(SPenStatus.IDLE)
    }

    // A pending click must never be delivered to a different or newly connected HID host.
    fun cancelGesture() {
        handler.removeCallbacks(emitSingle)
        downAt = null
        pendingClickAt = null
        lastAcceptedClickAt = null
    }

    private fun onButton(pressed: Boolean, timeMs: Long) {
        if (!listening) return
        if (pressed) {
            if (downAt == null) downAt = timeMs
            return
        }
        val start = downAt ?: return
        downAt = null
        if (timeMs - start !in 0..MAX_PRESS_MS) return
        val lastClick = lastAcceptedClickAt
        if (lastClick != null && timeMs - lastClick < DEBOUNCE_MS) return
        lastAcceptedClickAt = timeMs

        val firstClick = pendingClickAt
        if (firstClick != null) {
            handler.removeCallbacks(emitSingle)
            pendingClickAt = null
            if (timeMs - firstClick < DOUBLE_CLICK_MS) {
                onPage(PageDirection.PREVIOUS)
                return
            }
            // The looper may still be processing an event when the first timer expires.
            onPage(PageDirection.NEXT)
        }
        pendingClickAt = timeMs
        val remaining = (timeMs + DOUBLE_CLICK_MS - SystemClock.uptimeMillis()).coerceAtLeast(0)
        handler.postDelayed(emitSingle, remaining)
    }

    private companion object {
        const val DOUBLE_CLICK_MS = 350L
        const val DEBOUNCE_MS = 40L
        const val MAX_PRESS_MS = 450L
    }
}
