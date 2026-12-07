package com.nuvio.tv.data.local

import android.content.Context
import com.nuvio.tv.core.player.LetterboxRenderPolicy
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DeviceLocalPlayerPreferencesTest {

    private lateinit var tempDir: File
    private lateinit var context: Context
    private lateinit var preferences: DeviceLocalPlayerPreferences

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("device_local_player_prefs_test").toFile()
        context = mockk<Context>(relaxed = true) {
            every { applicationContext } returns this
            every { filesDir } returns tempDir
        }
        preferences = DeviceLocalPlayerPreferences(context)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun defaultValues() = runTest {
        assertFalse(preferences.playerStatsHudButtonEnabled.first())
        assertFalse(preferences.playerStatsHudActive.first())
        assertEquals(LetterboxRenderPolicy.defaultTransparentLetterbox(), preferences.transparentLetterbox.first())
        assertFalse(preferences.zeroDoviLevel5.first())
        // CM v2.9 to CM v4.0 is on; of its levels only the brightness trims start off.
        assertEquals(
            DvCmV40UpgradeSettings(
                enabled = true,
                sourcePrimaries = true,
                saturationTrims = true,
                luminanceTrims = false
            ),
            preferences.dvCmV40Upgrade.first()
        )
    }

    @Test
    fun dvCmV40UpgradePersistsEachChoiceOnDevice() = runTest {
        val changed = DvCmV40UpgradeSettings(
            enabled = false,
            sourcePrimaries = false,
            saturationTrims = false,
            luminanceTrims = true
        )
        preferences.setDvCmV40Upgrade(changed)
        assertEquals(changed, preferences.dvCmV40Upgrade.first())

        val oneBack = changed.copy(sourcePrimaries = true)
        preferences.setDvCmV40Upgrade(oneBack)
        assertEquals(oneBack, preferences.dvCmV40Upgrade.first())
    }

    @Test
    fun twoDvCmV40ChoicesMadeFromOneShownStateBothStay() = runTest {
        // Two rows toggled before the first write reaches the screen: both callbacks hold the same shown state.
        val shown = preferences.dvCmV40Upgrade.first()
        val sourcePrimaries = !shown.sourcePrimaries
        val saturationTrims = !shown.saturationTrims
        preferences.updateDvCmV40Upgrade { it.copy(sourcePrimaries = sourcePrimaries) }
        preferences.updateDvCmV40Upgrade { it.copy(saturationTrims = saturationTrims) }

        val stored = preferences.dvCmV40Upgrade.first()
        assertFalse(stored.sourcePrimaries)
        assertFalse(stored.saturationTrims)
    }

    @Test
    fun transparentLetterboxPersistsOnDevice() = runTest {
        preferences.setTransparentLetterbox(true)
        assertTrue(preferences.transparentLetterbox.first())

        preferences.setTransparentLetterbox(false)
        assertFalse(preferences.transparentLetterbox.first())
    }

    @Test
    fun zeroDoviLevel5PersistsOnDevice() = runTest {
        preferences.setZeroDoviLevel5(true)
        assertTrue(preferences.zeroDoviLevel5.first())

        preferences.setZeroDoviLevel5(false)
        assertFalse(preferences.zeroDoviLevel5.first())
    }

    @Test
    fun enablingButtonDoesNotAutoEnableHud() = runTest {
        preferences.setPlayerStatsHudButtonEnabled(true)

        assertTrue(preferences.playerStatsHudButtonEnabled.first())
        assertFalse(preferences.playerStatsHudActive.first())
    }

    @Test
    fun togglingHudActivePersists() = runTest {
        preferences.setPlayerStatsHudButtonEnabled(true)
        preferences.setPlayerStatsHudActive(true)

        assertTrue(preferences.playerStatsHudButtonEnabled.first())
        assertTrue(preferences.playerStatsHudActive.first())

        preferences.setPlayerStatsHudActive(false)
        assertTrue(preferences.playerStatsHudButtonEnabled.first())
        assertFalse(preferences.playerStatsHudActive.first())
    }

    @Test
    fun disablingButtonDisablesHudActiveState() = runTest {
        preferences.setPlayerStatsHudButtonEnabled(true)
        preferences.setPlayerStatsHudActive(true)

        assertTrue(preferences.playerStatsHudButtonEnabled.first())
        assertTrue(preferences.playerStatsHudActive.first())

        // Disabling advanced setting option will disable HUD regardless of previous state
        preferences.setPlayerStatsHudButtonEnabled(false)

        assertFalse(preferences.playerStatsHudButtonEnabled.first())
        assertFalse(preferences.playerStatsHudActive.first())
    }

    @Test
    fun reEnablingButtonKeepsHudDisabled() = runTest {
        preferences.setPlayerStatsHudButtonEnabled(true)
        preferences.setPlayerStatsHudActive(true)
        preferences.setPlayerStatsHudButtonEnabled(false)

        // Re-enabling advanced setting should ONLY enable the button, HUD should remain disabled
        preferences.setPlayerStatsHudButtonEnabled(true)

        assertTrue(preferences.playerStatsHudButtonEnabled.first())
        assertFalse(preferences.playerStatsHudActive.first())
    }
}
