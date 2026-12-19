package com.nuvio.tv.core.player

import com.nuvio.tv.core.player.DoviRpuBuilder.Outcome
import com.nuvio.tv.core.util.DebugSwitches

/**
 * ROADMAP DV4.14: the look a playback manifest carries. hdr-analyze's `mkvdovi manifest` gives an HDR10
 * title the per-shot L3, L8 and L2 trims of its `--look` (`auto` by default), and the player writes them
 * into every shot's RPU ([DoviRpuBuilder.renderManifestShot]). A manifest made before the look, and every
 * HLG manifest, has none and gets L1 only, as before.
 *
 * `adb shell setprop debug.nuvio.dv_manifest_look off` ([SWITCH]) writes L1 only from every manifest, for
 * an A/B on the TV; any other value, or none, writes the look. Read once per extractor, the way
 * [DvManifestFolder] reads [ShotListManifests.URL_SWITCH].
 */
internal object DvManifestLook {

    const val SWITCH = "debug.nuvio.dv_manifest_look"

    /** Whether the player writes a manifest's look: unless [property] is `off` (or 0, false, no). */
    fun applies(property: String?): Boolean = DebugSwitches.parseFlag(property) != false

    /** [applies] for the [SWITCH] the box has set now. */
    fun fromSwitch(): Boolean = applies(DebugSwitches.property(SWITCH))

    /** The log's words for the look [name] the library reported, when looks are selected ([applied]). */
    fun describe(name: Outcome<String?>, applied: Boolean): String = when (name) {
        is Outcome.Failed -> "look unknown (${name.code}), " + if (applied) "selected if the manifest has one" else "L1 only ($SWITCH off)"
        is Outcome.Ok -> when {
            name.value == null -> "no look, L1 only"
            applied -> "look ${name.value} selected"
            else -> "look ${name.value} not selected, L1 only ($SWITCH off)"
        }
    }

    /** The switch state label for manifest logs (`on` or `off`). */
    fun switchState(applied: Boolean): String = if (applied) "on" else "off"
}
