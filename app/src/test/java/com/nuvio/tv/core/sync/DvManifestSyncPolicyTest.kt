package com.nuvio.tv.core.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * device. A profile import keeps local-only keys, so a remote snapshot cannot reset it either.
 */
class DvManifestSyncPolicyTest {
    @Test
    fun `the manifest toggle and folder are device-local player settings`() {
            assertTrue(key, shouldExcludePreferenceFromProfileSettingsSync("player_settings", key))
            assertFalse(key, shouldExcludePreferenceFromProfileSettingsSync("layout_settings", key))
        }
    }
}
