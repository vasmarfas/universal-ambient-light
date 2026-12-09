package com.vasmarfas.UniversalAmbientLight.ui.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.vasmarfas.UniversalAmbientLight.R
import com.vasmarfas.UniversalAmbientLight.common.TclBacklight
import com.vasmarfas.UniversalAmbientLight.common.util.AnalyticsHelper
import com.vasmarfas.UniversalAmbientLight.common.util.CaptureAvailabilityMonitor
import com.vasmarfas.UniversalAmbientLight.common.util.Preferences

/**
 * Яркость ленты вслед за «Подсветкой» ТВ TCL. Группа видна только при захвате экрана и
 * только там, где есть служба подсветки TCL.
 */
@Composable
internal fun ColumnScope.TvBacklightSection(prefs: Preferences, state: SettingsScreenState) {
    // Подсветку опрашивает только захват экрана: камере и эффектам настройка ни к чему
    if (state.captureSource != "screen") return
    val context = LocalContext.current
    // Проверка службы идёт в фоне, Handler-хелпер перечитывает готовый результат
    var available by remember { mutableStateOf(TclBacklight.isAvailable()) }
    DisposableEffect(Unit) {
        val monitor = if (!available) {
            CaptureAvailabilityMonitor(TclBacklight::isAvailable) { available = true }.also { it.start() }
        } else null
        onDispose { monitor?.stop() }
    }
    if (!available) return
    SettingsGroup(title = stringResource(R.string.pref_group_tv_backlight)) {
        CheckBoxPreference(
            prefs = prefs,
            keyRes = R.string.pref_key_backlight_follow_enabled,
            title = stringResource(R.string.pref_title_backlight_follow_enabled),
            summary = stringResource(R.string.pref_summary_backlight_follow_enabled),
            onValueChange = { enabled ->
                AnalyticsHelper.logSettingChanged(context, "backlight_follow_enabled", enabled.toString())
            }
        )
        SliderPreference(
            prefs = prefs,
            keyRes = R.string.pref_key_backlight_follow_min,
            title = stringResource(R.string.pref_title_backlight_follow_min),
            range = 0..100,
            summaryProvider = { "${it}%" },
            onValueChange = { newValue ->
                AnalyticsHelper.logSettingChanged(context, "backlight_follow_min", newValue.toString())
            }
        )
    }
}
