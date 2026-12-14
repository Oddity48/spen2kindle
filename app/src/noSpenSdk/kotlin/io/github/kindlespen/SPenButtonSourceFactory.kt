package io.github.kindlespen

import android.app.Activity

@Suppress("UNUSED_PARAMETER")
internal fun createSPenButtonSource(activity: Activity): SPenButtonSource = object : SPenButtonSource {
    override fun start(
        onButton: (Boolean, Long) -> Unit,
        onStatus: (SPenStatus) -> Unit,
    ) = onStatus(SPenStatus.MISSING_SDK)

    override fun stop() = Unit
}
