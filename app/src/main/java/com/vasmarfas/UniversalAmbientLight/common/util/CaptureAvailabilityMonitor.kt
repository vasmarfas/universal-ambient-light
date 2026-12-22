package com.vasmarfas.UniversalAmbientLight.common.util

import android.os.Handler
import android.os.Looper

internal class CaptureAvailabilityMonitor(
    private val mIsAvailable: () -> Boolean,
    private var mChecksRemaining: Int = 20,
    private val mOnAvailable: () -> Unit,
) {
    private val mHandler = Handler(Looper.getMainLooper())
    private val mCheck = object : Runnable {
        override fun run() {
            if (mIsAvailable()) {
                mOnAvailable()
                return
            }
            if (--mChecksRemaining > 0) mHandler.postDelayed(this, 250L)
        }
    }

    fun start() {
        mHandler.post(mCheck)
    }

    fun stop() {
        mHandler.removeCallbacks(mCheck)
    }
}
