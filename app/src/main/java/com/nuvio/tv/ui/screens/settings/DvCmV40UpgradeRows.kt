package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import com.nuvio.tv.data.local.DvCmV40UpgradeSettings

/**
 * Dolby Vision CM v2.9 to CM v4.0 (`core/player/DvCmV40Upgrade.kt`): the switch, and under it one
 * row per CM v4.0 level the player can fill from the stream. A level row that is off leaves that
 * level at its safe default. L3 and L11 have no row: a CM v2.9 stream holds nothing to fill them from.
 */
@Composable
internal fun DvCmV40UpgradeRows(
    settings: DvCmV40UpgradeSettings,
    enabled: Boolean,
    onUpdate: PlaybackSettingsUpdate
) {
    SettingsToggleRow(
        title = stringResource(R.string.playback_dv_cm40_title),
        subtitle = stringResource(R.string.playback_dv_cm40_sub),
        checked = settings.enabled,
        onToggle = { onUpdate { setDvCmV40Upgrade(settings.copy(enabled = !settings.enabled)) } },
        enabled = enabled
    )
    val levelRowsEnabled = enabled && settings.enabled
    SettingsToggleRow(
        title = stringResource(R.string.playback_dv_cm40_l9_title),
        subtitle = stringResource(R.string.playback_dv_cm40_l9_sub),
        checked = settings.sourcePrimaries,
        onToggle = { onUpdate { setDvCmV40Upgrade(settings.copy(sourcePrimaries = !settings.sourcePrimaries)) } },
        enabled = levelRowsEnabled
    )
    SettingsToggleRow(
        title = stringResource(R.string.playback_dv_cm40_l8_saturation_title),
        subtitle = stringResource(R.string.playback_dv_cm40_l8_saturation_sub),
        checked = settings.saturationTrims,
        onToggle = { onUpdate { setDvCmV40Upgrade(settings.copy(saturationTrims = !settings.saturationTrims)) } },
        enabled = levelRowsEnabled
    )
    SettingsToggleRow(
        title = stringResource(R.string.playback_dv_cm40_l8_luminance_title),
        subtitle = stringResource(R.string.playback_dv_cm40_l8_luminance_sub),
        checked = settings.luminanceTrims,
        onToggle = { onUpdate { setDvCmV40Upgrade(settings.copy(luminanceTrims = !settings.luminanceTrims)) } },
        enabled = levelRowsEnabled
    )
}
