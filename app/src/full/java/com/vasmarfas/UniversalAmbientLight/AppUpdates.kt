package com.vasmarfas.UniversalAmbientLight

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

internal class AppUpdates(private val mActivity: ComponentActivity) {
    private var mChecked = false
    private val mSettings = mActivity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (GitHubUpdate.state == GitHubUpdate.State.PERMISSION &&
            mActivity.packageManager.canRequestPackageInstalls()
        ) {
            GitHubUpdate.download(mActivity.applicationContext)
        }
    }

    fun onResume() {
        if (!mChecked) {
            mChecked = true
            GitHubUpdate.check()
        }
    }

    private fun confirmIfNeeded() {
        val intent = GitHubUpdate.confirmation ?: return
        GitHubUpdate.confirmation = null
        try {
            mActivity.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            GitHubUpdate.fail(e)
        } catch (e: SecurityException) {
            GitHubUpdate.fail(e)
        }
    }

    private fun accept() {
        if (mActivity.packageManager.canRequestPackageInstalls()) {
            GitHubUpdate.download(mActivity.applicationContext)
            return
        }
        try {
            GitHubUpdate.state = GitHubUpdate.State.PERMISSION
            mSettings.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${mActivity.packageName}".toUri()))
        } catch (e: ActivityNotFoundException) {
            GitHubUpdate.fail(e)
        } catch (e: SecurityException) {
            GitHubUpdate.fail(e)
        }
    }

    @Composable
    fun Dialog() {
        val state = GitHubUpdate.state
        val confirmation = GitHubUpdate.confirmation
        if (confirmation != null) {
            DisposableEffect(confirmation) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) confirmIfNeeded()
                }
                mActivity.lifecycle.addObserver(observer)
                onDispose { mActivity.lifecycle.removeObserver(observer) }
            }
        }
        val text = when (state) {
            GitHubUpdate.State.IDLE, GitHubUpdate.State.CHECKING -> return
            GitHubUpdate.State.AVAILABLE -> stringResource(R.string.update_offer, GitHubUpdate.version)
            GitHubUpdate.State.PERMISSION -> stringResource(R.string.update_permission)
            GitHubUpdate.State.DOWNLOADING -> stringResource(R.string.update_progress, GitHubUpdate.progress)
            GitHubUpdate.State.INSTALLING -> stringResource(R.string.update_installing)
            GitHubUpdate.State.FAILED -> stringResource(R.string.update_failed)
        }
        val busy = state == GitHubUpdate.State.DOWNLOADING || state == GitHubUpdate.State.INSTALLING
        var hidden by remember(busy) { mutableStateOf(false) }
        if (busy && hidden) return
        val dismiss = {
            if (busy) hidden = true else GitHubUpdate.dismiss()
        }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.update_title)) },
            text = { Text(text) },
            confirmButton = {
                if (!busy) {
                    TextButton(onClick = ::accept) {
                        Text(stringResource(if (state == GitHubUpdate.State.PERMISSION) {
                            R.string.setup_required_open_settings
                        } else {
                            R.string.update_download
                        }))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = dismiss) {
                    Text(stringResource(if (busy) R.string.action_close else R.string.devices_led_mismatch_later))
                }
            }
        )
    }
}
