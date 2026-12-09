package com.nuvio.tv.ui.screens.player

import android.util.Log
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.player.DvCmStatus
import com.nuvio.tv.core.streams.StreamBadgeMatcher
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.ui.components.StreamImportedBadgeChip
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay

sealed interface PlayerBadge {
    data class Pack(val badge: StreamBadge) : PlayerBadge
    data class BuiltIn(@DrawableRes val res: Int) : PlayerBadge
    /** The fork's own: the CM version of the Dolby Vision metadata, which no badge pack knows. */
    data class Cm(val status: DvCmStatus) : PlayerBadge
}

/** The words of the CM badge. */
internal fun cmBadgeText(status: DvCmStatus): String = when (status) {
    DvCmStatus.SOURCE_V29 -> "CM 2.9"
    DvCmStatus.SOURCE_V40 -> "CM 4.0"
    DvCmStatus.UPGRADED -> "CM 2.9 → 4.0"
    DvCmStatus.UPGRADED_LOOK -> "CM 2.9 → 4.0 LOOK"
}

/**
 * [badges] with the CM badge right after the Dolby Vision badge (the built-in picture, or a pack
 * badge named DV), so it stays when the row is too wide and its last badges drop; at the end without one.
 */
internal fun withCmBadge(badges: List<PlayerBadge>, status: DvCmStatus?): List<PlayerBadge> {
    if (status == null) return badges
    val dv = badges.indexOfFirst {
        it is PlayerBadge.BuiltIn && it.res == R.drawable.badge_dv ||
            it is PlayerBadge.Pack && DV_PACK_NAME.containsMatchIn(it.badge.name)
    }
    val at = if (dv >= 0) dv + 1 else badges.size
    return badges.toMutableList().apply { add(at, PlayerBadge.Cm(status)) }
}

private val DV_PACK_NAME = Regex("""(?i)^(dv|dolby\s*vision)(?![a-z0-9])""")

@Composable
internal fun rememberPlayerBadges(viewModel: PlayerViewModel, uiState: PlayerUiState): List<PlayerBadge> {
    val filters = uiState.playerBadgeFilters
    val enabled = uiState.showPlayerBadges
    // A new stream starts clean, so its row never carries the last stream's audio.
    var mediaInfo by remember(uiState.currentStreamUrl) { mutableStateOf(PlayerMediaInfo()) }
    var releaseText by remember(uiState.currentStreamUrl) { mutableStateOf("") }
    var fileName by remember(uiState.currentStreamUrl) { mutableStateOf("") }
    val selectedAudio = uiState.audioTracks.firstOrNull { it.isSelected }
    LaunchedEffect(
        enabled,
        filters,
        uiState.showControls,
        uiState.isBuffering,
        uiState.currentStreamUrl,
        uiState.internalPlayerEngine,
        selectedAudio?.index
    ) {
        // Read while it buffers too: the tracks are known before the first frame, so the row is
        // filled in by the time playback starts. Buffering stays a key so the end of it reads at once.
        if (!enabled || !uiState.showControls) return@LaunchedEffect
        // Read again while the row shows: adaptive streams change resolution, and mpv knows the picture only once decoded.
        var quickReads = 0
        while (true) {
            val info = viewModel.playerMediaInfo().keepingAudioOf(mediaInfo, audioSelected = selectedAudio != null)
            if (info != mediaInfo) mediaInfo = info
            val release = viewModel.playingReleaseText()
            if (release != releaseText) releaseText = release
            val file = viewModel.playingFileName()
            if (file != fileName) fileName = file
            // Look again sooner while the row is still filling in or the player catches up with a switch;
            // capped, as a stream with no audio never completes and a source's track ids may never meet.
            val switching = info.audioTrackId != null && selectedAudio?.trackId != null && info.audioTrackId != selectedAudio.trackId
            val settling = switching || !info.isComplete || !info.hdrKnown
            delay(if (settling && quickReads++ < MAX_QUICK_READS) QUICK_REFRESH_MS else BADGE_REFRESH_MS)
        }
    }
    if (!enabled) return emptyList()
    // Follow the track the player is playing, which lags the selection for a moment after a switch.
    val playingAudio = playingAudioTrack(uiState.audioTracks, mediaInfo)
    val audioFromRelease = releaseDescribesTrack(uiState.audioTracks, playingAudio)
    if (filters.isEmpty()) {
        return remember(mediaInfo, releaseText, audioFromRelease) {
            withCmBadge(builtInPlayerBadges(mediaInfo, releaseText, audioFromRelease).map { PlayerBadge.BuiltIn(it) }, mediaInfo.dvCm)
        }
    }
    val language = mediaInfo.audioLanguage ?: playingAudio?.language
    val languageTokens = playbackLanguageTokens(language)
    val playing = playerBadgePlayingText(mediaInfo, languageTokens, releaseText, fileName, audioFromRelease)
    val text = playerBadgeMatchText(mediaInfo, languageTokens, releaseText, fileName, audioFromRelease)
    LaunchedEffect(text) {
        Log.d(TAG, "BADGE_MATCH: \"$text\"")
    }
    return remember(playing, text, filters, mediaInfo.dvCm) {
        val pack = StreamBadgeMatcher.matchedPlayerBadges(
            playing.takeIf { it.isNotBlank() },
            listOfNotNull(text.takeIf { it.isNotBlank() }),
            filters
        )
            .filter { it.imageURL.isNotBlank() }
            .map { PlayerBadge.Pack(it) }
        withCmBadge(pack, mediaInfo.dvCm)
    }
}

/** Not focusable; when the row is too wide the last badges drop first (channels, then Atmos). */
@Composable
internal fun PlayerBadges(
    badges: List<PlayerBadge>,
    modifier: Modifier = Modifier
) {
    val gapDp = NuvioTheme.spacing.xs
    Layout(
        content = {
            badges.forEach { badge ->
                when (badge) {
                    is PlayerBadge.Pack -> StreamImportedBadgeChip(badge = badge.badge)
                    is PlayerBadge.BuiltIn -> Image(
                        painter = painterResource(id = badge.res),
                        contentDescription = null,
                        modifier = Modifier.height(PLAYER_BADGE_HEIGHT),
                        contentScale = ContentScale.FillHeight
                    )
                    is PlayerBadge.Cm -> CmBadgeChip(badge.status)
                }
            }
        },
        modifier = modifier
    ) { measurables, constraints ->
        val gap = gapDp.roundToPx()
        val placeables = measurables.map { it.measure(Constraints(maxWidth = constraints.maxWidth)) }
        var width = 0
        var visibleCount = 0
        for (placeable in placeables) {
            val next = if (visibleCount == 0) placeable.width else width + gap + placeable.width
            if (next > constraints.maxWidth) break
            width = next
            visibleCount++
        }
        val visible = placeables.take(visibleCount)
        val height = visible.maxOfOrNull { it.height } ?: 0
        layout(width, height) {
            var x = 0
            visible.forEach { placeable ->
                placeable.placeRelative(x, (height - placeable.height) / 2)
                x += placeable.width + gap
            }
        }
    }
}

/** Gold outline like the pack's Dolby Vision badge; filled when the manifest's look is on. */
@Composable
private fun CmBadgeChip(status: DvCmStatus) {
    val filled = status == DvCmStatus.UPGRADED_LOOK
    Box(
        modifier = Modifier
            .height(PLAYER_BADGE_HEIGHT)
            .then(if (filled) Modifier.background(CM_GOLD, CM_SHAPE) else Modifier)
            .border(1.dp, CM_GOLD, CM_SHAPE)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = cmBadgeText(status),
            style = MaterialTheme.typography.labelSmall,
            color = if (filled) Color.Black else CM_GOLD
        )
    }
}

private const val TAG = "PlayerBadges"
private val CM_GOLD = Color(0xFFFFD500)
private val CM_SHAPE = RoundedCornerShape(6.dp)
private val PLAYER_BADGE_HEIGHT = 20.dp
private const val BADGE_REFRESH_MS = 1_000L
private const val QUICK_REFRESH_MS = 250L
private const val MAX_QUICK_READS = 40
