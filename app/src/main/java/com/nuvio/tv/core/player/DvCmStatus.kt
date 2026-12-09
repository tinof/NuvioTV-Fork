package com.nuvio.tv.core.player

/**
 * The content-mapping (CM) version of the Dolby Vision metadata this playback sends to the TV,
 * for the player's badge row and stats HUD: the source's own version, or the CM v4.0 upgrade
 * (DV8), with the manifest's look (DV8.6) when a manifest's shots took it.
 */
enum class DvCmStatus {
    /** CM v2.9 as stored; the upgrade is off or did not take an RPU. */
    SOURCE_V29,

    /** CM v4.0 as stored. */
    SOURCE_V40,

    /** CM v2.9 upgraded to CM v4.0 with the static metadata alone. */
    UPGRADED,

    /** CM v2.9 upgraded to CM v4.0, with the look of the title's manifest. */
    UPGRADED_LOOK;

    companion object {
        /**
         * What the upgrade did wins over the source's version: [sourceCmVersion] (29 or 40, from the
         * first RPU read before any rewrite) speaks only while no RPU has been upgraded.
         */
        fun of(upgraded: Boolean, look: Boolean, sourceCmVersion: Int?): DvCmStatus? = when {
            look -> UPGRADED_LOOK
            upgraded -> UPGRADED
            sourceCmVersion == 40 -> SOURCE_V40
            sourceCmVersion == 29 -> SOURCE_V29
            else -> null
        }
    }
}
