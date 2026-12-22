package com.vasmarfas.UniversalAmbientLight

import android.app.Activity
import android.content.IntentSender
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import com.vasmarfas.UniversalAmbientLight.common.util.AnalyticsHelper

internal class AppUpdates(private val mActivity: ComponentActivity) {
    private val mManager = AppUpdateManagerFactory.create(mActivity)
    private var mOffered = false
    private var mImmediate = false
    private var mDownloaded by mutableStateOf(false)
    private var mDeferred = false
    private val mLauncher = mActivity.registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            AnalyticsHelper.logAppUpdateCancelled(mActivity)
        } else if (mImmediate) {
            AnalyticsHelper.logAppUpdateCompleted(mActivity)
        }
    }

    fun onResume() {
        mManager.appUpdateInfo.addOnSuccessListener(mActivity) { info ->
            if (!mActivity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@addOnSuccessListener
            if (info.installStatus() == InstallStatus.DOWNLOADED) {
                if (!mDeferred) mDownloaded = true
                return@addOnSuccessListener
            }
            val availability = info.updateAvailability()
            val resume = availability == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS
            val type = when {
                resume -> AppUpdateType.IMMEDIATE
                mOffered || availability != UpdateAvailability.UPDATE_AVAILABLE -> return@addOnSuccessListener
                info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) -> AppUpdateType.IMMEDIATE
                info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) -> AppUpdateType.FLEXIBLE
                else -> return@addOnSuccessListener
            }
            try {
                mImmediate = type == AppUpdateType.IMMEDIATE
                mOffered = mManager.startUpdateFlowForResult(
                    info, mLauncher, AppUpdateOptions.newBuilder(type).build()
                )
                if (mOffered && !resume) {
                    val mode = if (mImmediate) "immediate" else "flexible"
                    AnalyticsHelper.logAppUpdateRequested(mActivity, mode)
                }
            } catch (e: IntentSender.SendIntentException) {
                Log.w(TAG, "Cannot start Play update", e)
            }
        }.addOnFailureListener(mActivity) { Log.w(TAG, "Play update check failed", it) }
    }

    @Composable
    fun Dialog() {
        DisposableEffect(mManager) {
            val listener = InstallStateUpdatedListener { state ->
                if (state.installStatus() == InstallStatus.DOWNLOADED && !mDeferred) mDownloaded = true
            }
            mManager.registerListener(listener)
            onDispose { mManager.unregisterListener(listener) }
        }
        if (!mDownloaded) return
        val later = {
            mDeferred = true
            mDownloaded = false
        }
        AlertDialog(
            onDismissRequest = later,
            text = { Text(stringResource(R.string.play_update_ready)) },
            confirmButton = {
                TextButton(onClick = {
                    mDownloaded = false
                    mManager.completeUpdate().addOnFailureListener(mActivity) {
                        Log.w(TAG, "Cannot complete Play update", it)
                        mDownloaded = true
                    }
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = {
                TextButton(onClick = later) { Text(stringResource(R.string.devices_led_mismatch_later)) }
            }
        )
    }

    companion object {
        private const val TAG = "AppUpdates"
    }
}
