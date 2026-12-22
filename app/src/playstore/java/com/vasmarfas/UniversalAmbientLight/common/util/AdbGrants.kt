package com.vasmarfas.UniversalAmbientLight.common.util

import android.content.Context
import com.vasmarfas.UniversalAmbientLight.R
import dadb.Dadb

@Suppress("UNUSED_PARAMETER")
internal object AdbGrants {
    fun grantPermissions(context: Context) =
        AdbSetup.Outcome(false, context.getString(R.string.remote_error_activity_blocked))

    fun grantTclAutoStart(context: Context, dadb: Dadb) = Unit
}
