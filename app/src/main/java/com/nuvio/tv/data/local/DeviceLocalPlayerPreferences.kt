package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.nuvio.tv.ui.screens.player.AspectMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Dolby Vision CM v2.9 to CM v4.0 (`core/player/DvCmV40Upgrade.kt`): [enabled] adds the CM v4.0
 * extension to RPUs that lack it. [sourcePrimaries] takes L9 from the stream's mastering display
 * instead of the P3-D65 default; [saturationTrims] and [luminanceTrims] copy the 100-nit L2 trim
 * into an L8.
 */
data class DvCmV40UpgradeSettings(
    val enabled: Boolean = true,
    val sourcePrimaries: Boolean = true,
    val saturationTrims: Boolean = true,
    val luminanceTrims: Boolean = false,
)

/**
 * Device-local player preferences that are NOT tied to any profile.
 * These values stay on the device and are never synced across devices or profiles.
 *
 * Currently stores:
 *  - aspectMode  (player aspect ratio mode)
 *  - transparentLetterbox  (true-black bars; device compositor behavior)
 *  - zeroDoviLevel5  (ignore Dolby Vision L5 letterbox offsets; TV/device DV pipeline workaround)
 *  - dvCmV40Upgrade  (Dolby Vision CM v2.9 to CM v4.0 and its per-level choices; depends on the TV)
 *  - tunneledSurfaceFill  (ExoPlayer surface fill while tunneling; does not affect aspectMode)
 *  - playerStatsHudButtonEnabled  (whether stats overlay button is available in stream info)
 *  - playerStatsHudActive  (whether playback stats HUD is turned on by the user)
 *  - remoteButtons  (jobs given to remote keys while a video plays; each box has its own remote)
 *  - menuButton     (the coloured button that opens the long-press menu outside the player)
 *  - releaseDecoderOnBackground  (free the hardware decoder when the app leaves the foreground)
 */
@Singleton
class DeviceLocalPlayerPreferences @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val store: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
            androidx.datastore.preferences.core.emptyPreferences()
        }
    ) {
        context.preferencesDataStoreFile("device_local_player_prefs")
    }

    internal val backupStore: DataStore<Preferences> get() = store

    private val aspectModeKey = stringPreferencesKey("aspect_mode")
    private val transparentLetterboxKey = booleanPreferencesKey("transparent_letterbox")
    private val zeroDoviLevel5Key = booleanPreferencesKey("zero_dovi_level5")
    private val dvCmV40UpgradeKey = booleanPreferencesKey("dv_cm_v40_upgrade")
    private val dvCmV40SourcePrimariesKey = booleanPreferencesKey("dv_cm_v40_source_primaries")
    private val dvCmV40SaturationTrimsKey = booleanPreferencesKey("dv_cm_v40_saturation_trims")
    private val dvCmV40LuminanceTrimsKey = booleanPreferencesKey("dv_cm_v40_luminance_trims")
    private val tunneledSurfaceFillKey = booleanPreferencesKey("tunneled_surface_fill")
    private val playerStatsHudButtonEnabledKey = booleanPreferencesKey("player_stats_hud_enabled")
    private val playerStatsHudActiveKey = booleanPreferencesKey("player_stats_hud_active")
    private val releaseDecoderOnBackgroundKey = booleanPreferencesKey("release_decoder_on_background")
    private val tunnelFrameReportDecodersKey = stringSetPreferencesKey("tunnel_frame_report_decoders")
    private val remoteButtonsKey = stringPreferencesKey("remote_buttons")
    private val menuButtonKey = stringPreferencesKey("menu_button")

    val remoteButtons: Flow<RemoteButtonMap> = store.data.map { prefs ->
        RemoteButtonMap.decode(prefs[remoteButtonsKey])
    }

    suspend fun setRemoteButtons(map: RemoteButtonMap) {
        store.edit { prefs ->
            if (map == RemoteButtonMap.DEFAULT) prefs.remove(remoteButtonsKey) else prefs[remoteButtonsKey] = map.encode()
        }
    }

    /** Null: the coloured buttons do nothing outside the player. */
    val menuButton: Flow<MenuButton?> = store.data.map { prefs -> MenuButton.fromId(prefs[menuButtonKey]) }

    suspend fun setMenuButton(button: MenuButton?) {
        store.edit { prefs ->
            if (button == null) prefs.remove(menuButtonKey) else prefs[menuButtonKey] = button.id
        }
    }

    /** Video decoders (with the firmware) seen reporting tunnelled frames on this box. */
    val tunnelFrameReportDecoders: Flow<Set<String>> = store.data.map { prefs ->
        prefs[tunnelFrameReportDecodersKey] ?: emptySet()
    }

    suspend fun addTunnelFrameReportDecoder(key: String) {
        store.edit { prefs ->
            prefs[tunnelFrameReportDecodersKey] = (prefs[tunnelFrameReportDecodersKey] ?: emptySet()) + key
        }
    }

    val aspectMode: Flow<AspectMode> = store.data.map { prefs ->
        prefs[aspectModeKey]?.let {
            runCatching { AspectMode.valueOf(it) }.getOrDefault(AspectMode.ORIGINAL)
        } ?: AspectMode.ORIGINAL
    }

    suspend fun setAspectMode(mode: AspectMode) {
        store.edit { prefs ->
            prefs[aspectModeKey] = mode.name
        }
    }

    val transparentLetterbox: Flow<Boolean> = store.data.map { prefs ->
        prefs[transparentLetterboxKey] ?: com.nuvio.tv.core.player.LetterboxRenderPolicy.defaultTransparentLetterbox()
    }

    suspend fun setTransparentLetterbox(enabled: Boolean) {
        store.edit { prefs ->
            prefs[transparentLetterboxKey] = enabled
        }
    }

    val zeroDoviLevel5: Flow<Boolean> = store.data.map { prefs ->
        prefs[zeroDoviLevel5Key] ?: false
    }

    suspend fun setZeroDoviLevel5(enabled: Boolean) {
        store.edit { prefs ->
            prefs[zeroDoviLevel5Key] = enabled
        }
    }

    val dvCmV40Upgrade: Flow<DvCmV40UpgradeSettings> = store.data.map { prefs -> readDvCmV40Upgrade(prefs) }

    suspend fun setDvCmV40Upgrade(settings: DvCmV40UpgradeSettings) {
        updateDvCmV40Upgrade { settings }
    }

    /**
     * Applies [change] to the stored settings inside one edit, so two choices made from the same
     * shown state both stay.
     */
    suspend fun updateDvCmV40Upgrade(change: (DvCmV40UpgradeSettings) -> DvCmV40UpgradeSettings) {
        store.edit { prefs -> writeDvCmV40Upgrade(prefs, change(readDvCmV40Upgrade(prefs))) }
    }

    private fun readDvCmV40Upgrade(prefs: Preferences): DvCmV40UpgradeSettings {
        val defaults = DvCmV40UpgradeSettings()
        return DvCmV40UpgradeSettings(
            enabled = prefs[dvCmV40UpgradeKey] ?: defaults.enabled,
            sourcePrimaries = prefs[dvCmV40SourcePrimariesKey] ?: defaults.sourcePrimaries,
            saturationTrims = prefs[dvCmV40SaturationTrimsKey] ?: defaults.saturationTrims,
            luminanceTrims = prefs[dvCmV40LuminanceTrimsKey] ?: defaults.luminanceTrims,
        )
    }

    private fun writeDvCmV40Upgrade(prefs: MutablePreferences, settings: DvCmV40UpgradeSettings) {
        prefs[dvCmV40UpgradeKey] = settings.enabled
        prefs[dvCmV40SourcePrimariesKey] = settings.sourcePrimaries
        prefs[dvCmV40SaturationTrimsKey] = settings.saturationTrims
        prefs[dvCmV40LuminanceTrimsKey] = settings.luminanceTrims
    }

    val tunneledSurfaceFill: Flow<Boolean> = store.data.map { prefs ->
        prefs[tunneledSurfaceFillKey] ?: false
    }

    suspend fun setTunneledSurfaceFill(fill: Boolean) {
        store.edit { prefs ->
            prefs[tunneledSurfaceFillKey] = fill
        }
    }

    val playerStatsHudButtonEnabled: Flow<Boolean> = store.data.map { prefs ->
        prefs[playerStatsHudButtonEnabledKey] ?: false
    }

    /**
     * Alias for [playerStatsHudButtonEnabled] for backward compatibility with settings UI.
     */
    val playerStatsHudEnabled: Flow<Boolean> = playerStatsHudButtonEnabled

    val playerStatsHudActive: Flow<Boolean> = store.data.map { prefs ->
        prefs[playerStatsHudActiveKey] ?: false
    }

    suspend fun setPlayerStatsHudButtonEnabled(enabled: Boolean) {
        store.edit { prefs ->
            prefs[playerStatsHudButtonEnabledKey] = enabled
            if (!enabled) {
                // Disabling advanced setting option will disable HUD regardless of previous state
                prefs[playerStatsHudActiveKey] = false
            }
        }
    }

    /**
     * Alias for [setPlayerStatsHudButtonEnabled] for backward compatibility with settings UI.
     */
    suspend fun setPlayerStatsHudEnabled(enabled: Boolean) {
        setPlayerStatsHudButtonEnabled(enabled)
    }

    suspend fun setPlayerStatsHudActive(active: Boolean) {
        store.edit { prefs ->
            prefs[playerStatsHudActiveKey] = active
        }
    }

    val releaseDecoderOnBackground: Flow<Boolean> = store.data.map { prefs ->
        prefs[releaseDecoderOnBackgroundKey] ?: false
    }

    suspend fun setReleaseDecoderOnBackground(enabled: Boolean) {
        store.edit { prefs ->
            prefs[releaseDecoderOnBackgroundKey] = enabled
        }
    }
}
