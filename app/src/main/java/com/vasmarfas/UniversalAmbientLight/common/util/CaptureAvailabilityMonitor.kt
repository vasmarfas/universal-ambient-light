package com.vasmarfas.UniversalAmbientLight.common.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.vasmarfas.UniversalAmbientLight.common.MStarVssCaptureEncoder
import com.vasmarfas.UniversalAmbientLight.common.MtkMicapCaptureEncoder
import com.vasmarfas.UniversalAmbientLight.common.MtkThalCaptureEncoder

// Проверка передаётся в [mIsAvailable]: она сама не блокирует (первый вызов запускает
// её в фоне и возвращает false), а Handler перечитывает готовый результат, не добавляя
// корутину в Compose.
internal class CaptureAvailabilityMonitor(
    private val mIsAvailable: () -> Boolean,
    private val mOnAvailable: () -> Unit,
) {
    private val mHandler = Handler(Looper.getMainLooper())
    private var mChecksRemaining = 20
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

    companion object {
        fun isAvailable(context: Context): Boolean =
            MtkMicapCaptureEncoder.isAvailable(context) || MtkThalCaptureEncoder.isAvailable() ||
                MStarVssCaptureEncoder.isAvailable()
    }
}
