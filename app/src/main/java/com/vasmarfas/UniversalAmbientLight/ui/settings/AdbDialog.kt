package com.vasmarfas.UniversalAmbientLight.ui.settings

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.vasmarfas.UniversalAmbientLight.common.util.Preferences
import com.vasmarfas.UniversalAmbientLight.ui.remote.LocalRemote

@Composable
internal fun AdbDialog(context: Context, prefs: Preferences?, onDismiss: () -> Unit) {
    val remote = LocalRemote.current != null || prefs == null
    val actions = remember(remote, prefs) {
        if (prefs == null || remote) RemoteAdbActions() else LocalAdbActions(context, prefs)
    }
    AdbPairingDialog(context, actions, onDismiss)
}
