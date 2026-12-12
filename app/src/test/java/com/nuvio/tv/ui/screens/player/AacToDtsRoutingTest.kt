package com.nuvio.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import com.nuvio.tv.core.player.AacToDtsRouting
import com.nuvio.tv.core.player.AacToDtsRouting.Target
import com.nuvio.tv.core.player.AudioPassthroughPolicy
import com.nuvio.tv.data.local.AudioOutputChannels
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.SurroundChannelTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class AacToDtsRoutingTest {

    @Test
    fun monoAndStereoAac_areEligible() {
        assertTrue(AacToDtsRouting.isEligibleSource(aac(1)))
        assertTrue(AacToDtsRouting.isEligibleSource(aac(2)))
        assertTrue(AacToDtsRouting.isEligibleSource(aac(2, codecs = "mp4a.40.2")))
        assertTrue(AacToDtsRouting.isEligibleSource(aac(1, codecs = "mp4a.40.29")))
    }

    @Test
    fun multichannelUnknownEncryptedAndXheAac_areNotEligible() {
        assertFalse(AacToDtsRouting.isEligibleSource(aac(6)))
        assertFalse(AacToDtsRouting.isEligibleSource(aac(Format.NO_VALUE)))
        assertFalse(AacToDtsRouting.isEligibleSource(aac(2, codecs = "mp4a.40.42")))
        assertFalse(
            AacToDtsRouting.isEligibleSource(aac(2).buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build())
        )
    }

    @Test
    fun monoAndStereoFlac_areEligibleOnlyWhenTheRendererTakesFlac() {
        assertTrue(AacToDtsRouting.isEligibleSource(flac(1), flacAllowed = true))
        assertTrue(AacToDtsRouting.isEligibleSource(flac(2), flacAllowed = true))
        assertTrue(AacToDtsRouting.isEligibleSource(flac(2, sampleRate = 96_000), flacAllowed = true))
        assertFalse(AacToDtsRouting.isEligibleSource(flac(2), flacAllowed = false))
        assertFalse(AacToDtsRouting.isEligibleSource(flac(2)))
        assertFalse(AacToDtsRouting.isEligibleSource(flac(6), flacAllowed = true))
        assertFalse(AacToDtsRouting.isEligibleSource(flac(Format.NO_VALUE), flacAllowed = true))
        assertFalse(
            AacToDtsRouting.isEligibleSource(
                flac(2).buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build(),
                flacAllowed = true
            )
        )
        // The FLAC switch does not widen the AAC rule.
        assertFalse(AacToDtsRouting.isEligibleSource(aac(2, codecs = "mp4a.40.42"), flacAllowed = true))
    }

    @Test
    fun fivePointOne_isEligibleOnlyWhenAllowed() {
        assertTrue(AacToDtsRouting.isEligibleSource(aac(6), surroundAllowed = true))
        assertTrue(AacToDtsRouting.isEligibleSource(flac(6), flacAllowed = true, surroundAllowed = true))
        assertFalse(AacToDtsRouting.isEligibleSource(flac(6), flacAllowed = false, surroundAllowed = true))
        assertFalse(AacToDtsRouting.isEligibleSource(aac(6, codecs = "mp4a.40.42"), surroundAllowed = true))
        for (channels in listOf(Format.NO_VALUE, 0, 3, 4, 5, 7, 8)) {
            assertFalse("$channels", AacToDtsRouting.isEligibleSource(aac(channels), surroundAllowed = true))
        }
    }

    @Test
    fun surroundAllowed_yieldsToForceAc3AndToFewerSpeakers() {
        assertTrue(AacToDtsRouting.surroundAllowed(true, false, null, null))
        assertTrue(AacToDtsRouting.surroundAllowed(true, false, 6, 8))
        assertFalse(AacToDtsRouting.surroundAllowed(false, false, null, null))
        assertFalse(AacToDtsRouting.surroundAllowed(true, true, null, null))
        assertFalse(AacToDtsRouting.surroundAllowed(true, false, 2, null))
        assertFalse(AacToDtsRouting.surroundAllowed(true, false, null, 2))
    }

    @Test
    fun surroundAllowed_followsTheSettings() {
        val settings = PlayerSettings()
        assertTrue(dtsTranscodeSurroundAllowed(settings, true))
        assertFalse(dtsTranscodeSurroundAllowed(settings, false))
        assertFalse(dtsTranscodeSurroundAllowed(settings.copy(forceOpticalPassthrough = true), true))
        assertFalse(dtsTranscodeSurroundAllowed(settings.copy(surroundChannelTarget = SurroundChannelTarget.CH_2_0), true))
        assertTrue(dtsTranscodeSurroundAllowed(settings.copy(surroundChannelTarget = SurroundChannelTarget.CH_5_1), true))
        val stereo = settings.copy(audioOutputChannels = AudioOutputChannels.CHANNELS_2_0)
        assertTrue(dtsTranscodeSurroundAllowed(stereo, true))
        assertFalse(dtsTranscodeSurroundAllowed(stereo.copy(downmixEnabled = true), true))
        assertTrue(
            dtsTranscodeSurroundAllowed(
                settings.copy(downmixEnabled = true, audioOutputChannels = AudioOutputChannels.CHANNELS_5_1), true
            )
        )
    }

    @Test
    fun otherCodecs_areNotEligible() {
        for (mime in listOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_DTS)) {
            val format = Format.Builder().setSampleMimeType(mime).setChannelCount(2).setSampleRate(48_000).build()
            assertFalse(mime, AacToDtsRouting.isEligibleSource(format, flacAllowed = true))
        }
    }

    @Test
    fun sinkPrefersDts_onlyWhenTheSettingIsOnAndDtsCanPlay() {
        assertTrue(sink().prefersDtsTranscode(aac(2)))
        assertFalse(sink(transcodeAacToDts = false).prefersDtsTranscode(aac(2)))
        // 5.1 needs the surround switch, which the AAR in app/libs never gets.
        assertFalse(sink(hdAllowed = true, pinned = both).prefersDtsTranscode(aac(6)))
        assertFalse(sink(platformSupportsDts = false).prefersDtsTranscode(aac(2)))
    }

    @Test
    fun bluetoothSpeedAndPolicy_turnTheTranscodeOff() {
        assertFalse(sink(bluetooth = true).prefersDtsTranscode(aac(2)))

        val faster = sink()
        faster.setPlaybackParameters(PlaybackParameters(1.25f))
        assertFalse(faster.prefersDtsTranscode(aac(2)))
        faster.setPlaybackParameters(PlaybackParameters.DEFAULT)
        assertTrue(faster.prefersDtsTranscode(aac(2)))

        assertFalse(sink(policy = AudioPassthroughPolicy(allowDts = false)).prefersDtsTranscode(aac(2)))
        assertFalse(
            sink(
                policy = AudioPassthroughPolicy(learnedDeniedGroups = setOf(AudioPassthroughPolicy.Group.DTS))
            ).prefersDtsTranscode(aac(2))
        )
    }

    // --- target choice (D1, D6) ---

    private fun choose(hdAllowed: Boolean = true, forced: Target? = null, hd: Boolean, core: Boolean) =
        AacToDtsRouting.chooseTarget(true, true, hdAllowed, forced, { hd }, { core })

    @Test
    fun chooseTarget_followsTheSinkAndTheSwitches() {
        assertEquals(Target.HD, choose(hd = true, core = true))
        assertEquals(Target.CORE, choose(hd = false, core = true))
        assertEquals(Target.NONE, choose(hd = false, core = false))
        assertEquals(Target.CORE, choose(hdAllowed = false, hd = true, core = true))
        assertEquals(Target.CORE, choose(forced = Target.CORE, hd = true, core = true))
        assertEquals(Target.HD, choose(forced = Target.HD, hd = false, core = true))
        assertEquals(Target.NONE, choose(forced = Target.HD, hd = false, core = false))
        assertEquals(Target.CORE, choose(hdAllowed = false, forced = Target.HD, hd = true, core = true))
        assertEquals(Target.NONE, AacToDtsRouting.chooseTarget(false, true, true, null, { true }, { true }))
        assertEquals(Target.NONE, AacToDtsRouting.chooseTarget(true, false, true, null, { true }, { true }))
    }

    @Test
    fun targetOverride_parsesHdAndCoreOnly() {
        assertEquals(Target.HD, AacToDtsRouting.parseTargetOverride("hd"))
        assertEquals(Target.CORE, AacToDtsRouting.parseTargetOverride(" CORE "))
        assertNull(AacToDtsRouting.parseTargetOverride(null))
        assertNull(AacToDtsRouting.parseTargetOverride("auto"))
        assertNull(AacToDtsRouting.parseTargetOverride(""))
    }

    @Test
    fun hdAllowed_needsNoStepDownNoForcedCoreAndARendererThatWritesIt() {
        assertTrue(AacToDtsRouting.hdAllowed(streamSteppedDown = false, override = null, rendererWritesHd = true))
        assertTrue(AacToDtsRouting.hdAllowed(streamSteppedDown = false, override = Target.HD, rendererWritesHd = true))
        assertFalse(AacToDtsRouting.hdAllowed(streamSteppedDown = true, override = null, rendererWritesHd = true))
        assertFalse(AacToDtsRouting.hdAllowed(streamSteppedDown = false, override = Target.CORE, rendererWritesHd = true))
        // An AAR from before the DTS-HD port: the app never asks for DTS-HD MA.
        assertFalse(AacToDtsRouting.hdAllowed(streamSteppedDown = false, override = null, rendererWritesHd = false))
    }

    @Test
    fun rendererApiMapping_matchesTheModuleConstants() {
        assertEquals(-1, FfmpegRendererDtsHd.overrideValue(null))
        assertEquals(1, FfmpegRendererDtsHd.overrideValue(Target.CORE))
        assertEquals(2, FfmpegRendererDtsHd.overrideValue(Target.HD))
        assertEquals(Target.NONE, FfmpegRendererDtsHd.targetOf(0))
        assertEquals(Target.CORE, FfmpegRendererDtsHd.targetOf(1))
        assertEquals(Target.HD, FfmpegRendererDtsHd.targetOf(2))
        assertEquals(Target.NONE, FfmpegRendererDtsHd.targetOf(7))
        // writesHd follows the AAR (or module) the app is built with.
        val hasApi = runCatching {
            androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer::class.java
                .getMethod("setTranscodeAacToDtsHd", Boolean::class.javaPrimitiveType)
        }.isSuccess
        assertEquals(hasApi, FfmpegRendererDtsHd.writesHd)
        // And so does 5.1, which needs the HD API too.
        val hasSurround = runCatching {
            androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer::class.java
                .getMethod("setDtsTranscodeSurround", Boolean::class.javaPrimitiveType)
        }.isSuccess
        assertEquals(hasSurround, FfmpegRendererDtsHd.writesSurround)
    }

    @Test
    fun theTranscodeFormatIsMarked_realDtsHdIsNot() {
        assertTrue(AacToDtsRouting.isDtsHdTranscodeOutput(AacToDtsRouting.DTS_HD_OUTPUT_FORMAT))
        val realDtsHd = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS_HD).setChannelCount(2).build()
        assertFalse(AacToDtsRouting.isDtsHdTranscodeOutput(realDtsHd))
        assertFalse(AacToDtsRouting.isDtsHdTranscodeOutput(AacToDtsRouting.DTS_OUTPUT_FORMAT))
    }

    @Test
    fun fivePointOne_asksForAndWritesSixChannels() {
        assertEquals(6, AacToDtsRouting.hdOutputFormat(6).channelCount)
        assertEquals(AacToDtsRouting.DTS_HD_OUTPUT_FORMAT, AacToDtsRouting.hdOutputFormat(2))
        assertEquals(AacToDtsRouting.DTS_HD_OUTPUT_FORMAT, AacToDtsRouting.hdOutputFormat(1))
        assertTrue(AacToDtsRouting.isDtsHdTranscodeOutput(AacToDtsRouting.DTS_HD_SURROUND_OUTPUT_FORMAT))
    }

    @Test
    fun sinkTarget_fivePointOneIsDtsHdOrPcm() {
        val surround = sink(hdAllowed = true, pinned = both, surround = true)
        assertEquals(Target.HD, surround.dtsTranscodeTarget(aac(6)))
        assertEquals(AacToDtsRouting.DTS_HD_SURROUND_OUTPUT_FORMAT, surround.dtsTranscodeOutputFormat(aac(6)))
        assertEquals(AacToDtsRouting.DTS_HD_OUTPUT_FORMAT, surround.dtsTranscodeOutputFormat(aac(2)))
        // No DTS-HD on the output, a step-down or a forced core: stereo takes the core, 5.1 stays PCM.
        val withoutHd = listOf(
            sink(hdAllowed = true, pinned = setOf(C.ENCODING_DTS), surround = true),
            sink(hdAllowed = false, pinned = both, surround = true),
            sink(hdAllowed = true, pinned = both, forced = Target.CORE, surround = true)
        )
        for (sink in withoutHd) {
            assertEquals(Target.CORE, sink.dtsTranscodeTarget(aac(2)))
            assertEquals(Target.NONE, sink.dtsTranscodeTarget(aac(6)))
            assertNull(sink.dtsTranscodeOutputFormat(aac(6)))
        }
        // The query carries the six channels: an output that takes DTS-HD in stereo only says no.
        assertEquals(
            Target.NONE,
            sink(hdAllowed = true, pinned = both, surround = true, maxChannels = 2).dtsTranscodeTarget(aac(6))
        )
    }

    @Test
    fun sinkTarget_surroundAacOnTheDolbyDigitalPathStaysThere() {
        val sink = sink(hdAllowed = true, pinned = both, surround = true)
        sink.setAc3TranscodeMimes(setOf(MimeTypes.AUDIO_AAC))
        assertEquals(Target.NONE, sink.dtsTranscodeTarget(aac(6)))
        assertEquals(Target.HD, sink.dtsTranscodeTarget(aac(2)))
    }

    private val both = setOf(C.ENCODING_DTS, C.ENCODING_DTS_HD)

    // --- the sink's answer (Codex 1: Media3 opens the core for DTS-HD on a DTS-only output) ---

    @Test
    fun sinkTarget_hdOnlyWhenDtsHdOpensAsItself() {
        val both = setOf(C.ENCODING_DTS, C.ENCODING_DTS_HD)
        assertEquals(Target.HD, sink(hdAllowed = true, pinned = both).dtsTranscodeTarget(aac(2)))
        assertEquals(Target.HD, sink(hdAllowed = true, pinned = both).dtsTranscodeTarget(aac(1)))
        // A DTS-only output: Media3 says "directly" for DTS-HD and would open the core.
        assertEquals(Target.CORE, sink(hdAllowed = true, pinned = setOf(C.ENCODING_DTS)).dtsTranscodeTarget(aac(2)))
        // Live capabilities (no pinned set): not known, so the core.
        assertEquals(Target.CORE, sink(hdAllowed = true, pinned = null).dtsTranscodeTarget(aac(2)))
        assertEquals(Target.CORE, sink(hdAllowed = false, pinned = both).dtsTranscodeTarget(aac(2)))
        assertEquals(Target.NONE, sink(hdAllowed = true, pinned = both, platformSupportsDts = false, platformSupportsDtsHd = false)
            .dtsTranscodeTarget(aac(2)))
    }

    @Test
    fun sinkTarget_ownIecRoute_needsAnOutputThatListsDtsHd() {
        fun viaIec(pinned: Set<Int>?) = PlaybackSpeedAwareAudioSink(
            sink = com.nuvio.tv.ui.screens.player.iec.IecPassthroughAudioSink(
                sink = DtsCapableSink(true),
                trackFactory = ReadyIecFactory
            ),
            transcodeAacToDts = true,
            transcodeAacToDtsHd = true,
            pinnedOutputEncodings = pinned
        )
        assertEquals(Target.HD, viaIec(setOf(C.ENCODING_DTS, C.ENCODING_DTS_HD)).dtsTranscodeTarget(aac(2)))
        // The IEC engine would pack DTS-HD MA bursts for a receiver that lists only DTS: the core.
        assertEquals(Target.CORE, viaIec(setOf(C.ENCODING_DTS)).dtsTranscodeTarget(aac(2)))
        assertEquals(Target.CORE, viaIec(null).dtsTranscodeTarget(aac(1)))
    }

    @Test
    fun sinkTarget_whereDtsHdIsDeniedAndGoesAsItsCore_isTheCoreItself() {
        // DTS allowed, DTS-HD not: a real DTS-HD track is let through as its core, the transcode is not.
        val sink = PlaybackSpeedAwareAudioSink(
            sink = com.nuvio.tv.ui.screens.player.iec.IecPassthroughAudioSink(
                sink = DtsCapableSink(true),
                trackFactory = ReadyIecFactory,
                dtsHdAsCore = { true }
            ),
            passthroughPolicy = AudioPassthroughPolicy(learnedDeniedGroups = setOf(AudioPassthroughPolicy.Group.DTS_HD)),
            transcodeAacToDts = true,
            transcodeAacToDtsHd = true,
            dtsTranscodeSurround = true,
            pinnedOutputEncodings = setOf(C.ENCODING_DTS, C.ENCODING_DTS_HD)
        )
        val realDtsHd = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS_HD).setChannelCount(6).setSampleRate(48_000).build()
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(realDtsHd))
        assertEquals(Target.CORE, sink.dtsTranscodeTarget(aac(2)))
        assertEquals(Target.NONE, sink.dtsTranscodeTarget(aac(6)))
    }

    @Test
    fun aDtsHdTranscodeConfiguredForAnOutputWithoutDtsHd_isRefusedAsAFailedOpen() {
        // Defensive: the target choice never picks HD there, but should it arrive, the refusal
        // carries the marked format, so tryAacToDtsStepDown steps the stream to the core.
        val dtsOnly = sink(hdAllowed = true, pinned = setOf(C.ENCODING_DTS))
        dtsOnly.configure(AacToDtsRouting.DTS_HD_OUTPUT_FORMAT, 0, null)
        val refused = runCatching { dtsOnly.handleBuffer(ByteBuffer.allocate(16), 0L, 1) }.exceptionOrNull()
        assertTrue(refused is AudioSink.InitializationException)
        assertEquals(AacToDtsRouting.DTS_HD_OUTPUT_FORMAT, failedAudioTrackInputFormat(refused))
        assertEquals(
            AacToDtsStepDown.HD_OFF,
            aacToDtsStepDown(MimeTypes.AUDIO_AAC, failedAudioTrackInputFormat(refused)?.sampleMimeType)
        )
        // Still refused on the next buffer, until the next configure.
        assertTrue(runCatching { dtsOnly.handleBuffer(ByteBuffer.allocate(16), 0L, 1) }.isFailure)
        dtsOnly.configure(AacToDtsRouting.DTS_OUTPUT_FORMAT, 0, null)
        assertTrue(dtsOnly.handleBuffer(ByteBuffer.allocate(16), 0L, 1))

        val listsDtsHd = sink(hdAllowed = true, pinned = setOf(C.ENCODING_DTS, C.ENCODING_DTS_HD))
        listsDtsHd.configure(AacToDtsRouting.DTS_HD_OUTPUT_FORMAT, 0, null)
        assertTrue(listsDtsHd.handleBuffer(ByteBuffer.allocate(16), 0L, 1))
        // The forced-HD test switch writes DTS-HD MA on a DTS-only output on purpose.
        val forced = sink(hdAllowed = true, pinned = setOf(C.ENCODING_DTS), forced = Target.HD)
        forced.configure(AacToDtsRouting.DTS_HD_OUTPUT_FORMAT, 0, null)
        assertTrue(forced.handleBuffer(ByteBuffer.allocate(16), 0L, 1))
        // A real DTS-HD track (not marked) keeps Media3's core fallback.
        val realDtsHd = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS_HD).setChannelCount(6).setSampleRate(48_000).build()
        dtsOnly.configure(realDtsHd, 0, null)
        assertTrue(dtsOnly.handleBuffer(ByteBuffer.allocate(16), 0L, 1))
    }

    @Test
    fun sinkTarget_realDtsHdTracksKeepMedia3sCoreFallback() {
        // The check applies to the transcode's marked query only.
        val realDtsHd = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS_HD).setChannelCount(6).setSampleRate(48_000).build()
        assertEquals(
            AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY,
            sink(hdAllowed = true, pinned = setOf(C.ENCODING_DTS)).getFormatSupport(realDtsHd)
        )
    }

    @Test
    fun sinkTarget_policySpeedBluetoothAndTheSwitch() {
        val both = setOf(C.ENCODING_DTS, C.ENCODING_DTS_HD)
        val dtsHdDenied = AudioPassthroughPolicy(learnedDeniedGroups = setOf(AudioPassthroughPolicy.Group.DTS_HD))
        assertEquals(Target.CORE, sink(hdAllowed = true, pinned = both, policy = dtsHdDenied).dtsTranscodeTarget(aac(2)))
        assertEquals(Target.NONE, sink(hdAllowed = true, pinned = both, bluetooth = true).dtsTranscodeTarget(aac(2)))
        val faster = sink(hdAllowed = true, pinned = both)
        faster.setPlaybackParameters(PlaybackParameters(1.5f))
        assertEquals(Target.NONE, faster.dtsTranscodeTarget(aac(2)))
        assertEquals(Target.HD, sink(hdAllowed = true, pinned = setOf(C.ENCODING_DTS), forced = Target.HD).dtsTranscodeTarget(aac(2)))
        assertEquals(Target.CORE, sink(hdAllowed = true, pinned = both, forced = Target.CORE).dtsTranscodeTarget(aac(2)))
        assertEquals(AacToDtsRouting.DTS_HD_OUTPUT_FORMAT, sink(hdAllowed = true, pinned = both).dtsTranscodeOutputFormat(aac(2)))
        assertEquals(AacToDtsRouting.DTS_OUTPUT_FORMAT, sink(hdAllowed = false).dtsTranscodeOutputFormat(aac(2)))
        assertNull(sink(transcodeAacToDts = false).dtsTranscodeOutputFormat(aac(2)))
    }

    @Test
    fun rendererFlags_followTheSinkNotTheLiveValues() {
        // A debug switch set mid-playback (or a latched step-down) must not split the renderer
        // from the sink: the in-place resolve gives the renderer the sink's build-time values.
        val built = sink(hdAllowed = true, pinned = setOf(C.ENCODING_DTS, C.ENCODING_DTS_HD), surround = true)
        val live = AacToDtsRendererFlags(
            transcode = true, hdAllowed = false, surroundAllowed = false, override = Target.CORE
        )
        assertEquals(AacToDtsRendererFlags(true, true, true, null), aacToDtsRendererFlags(built) { live })
        assertEquals(live, aacToDtsRendererFlags(null) { live })
    }

    private object ReadyIecFactory : com.nuvio.tv.ui.screens.player.iec.IecAudioTrackFactory {
        override fun open(sampleRate: Int, channelCount: Int, bufferSizeBytes: Int, sessionId: Int) = null
        override fun iec61937Ready(): Boolean = true
    }

    private fun sink(
        transcodeAacToDts: Boolean = true,
        platformSupportsDts: Boolean = true,
        platformSupportsDtsHd: Boolean = true,
        bluetooth: Boolean = false,
        policy: AudioPassthroughPolicy = AudioPassthroughPolicy.ALLOW_ALL,
        hdAllowed: Boolean = false,
        pinned: Set<Int>? = null,
        forced: Target? = null,
        surround: Boolean = false,
        maxChannels: Int = 8
    ) = PlaybackSpeedAwareAudioSink(
        sink = DtsCapableSink(platformSupportsDts, platformSupportsDtsHd, maxChannels),
        forcePcmForBluetooth = bluetooth,
        passthroughPolicy = policy,
        transcodeAacToDts = transcodeAacToDts,
        transcodeAacToDtsHd = hdAllowed,
        dtsTranscodeSurround = surround,
        dtsTargetOverride = forced,
        pinnedOutputEncodings = pinned
    )

    private fun aac(channels: Int, codecs: String? = null): Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setCodecs(codecs)
            .setChannelCount(channels)
            .setSampleRate(48_000)
            .build()

    private fun flac(channels: Int, sampleRate: Int = 44_100): Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_FLAC)
            .setChannelCount(channels)
            .setSampleRate(sampleRate)
            .build()

    // Media3-like: DTS-HD plays "directly" whenever DTS does (it would open the core).
    private class DtsCapableSink(
        private val supportsDts: Boolean,
        private val supportsDtsHd: Boolean = true,
        private val maxChannels: Int = 8
    ) : AudioSink {
        override fun setListener(listener: AudioSink.Listener) = Unit
        override fun supportsFormat(format: Format): Boolean =
            getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED
        override fun getFormatSupport(format: Format): Int = when {
            format.channelCount > maxChannels -> AudioSink.SINK_FORMAT_UNSUPPORTED
            format.sampleMimeType == MimeTypes.AUDIO_DTS && !supportsDts -> AudioSink.SINK_FORMAT_UNSUPPORTED
            format.sampleMimeType == MimeTypes.AUDIO_DTS_HD && !supportsDts && !supportsDtsHd ->
                AudioSink.SINK_FORMAT_UNSUPPORTED
            else -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        }
        override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
            AudioOffloadSupport.DEFAULT_UNSUPPORTED
        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 0L
        override fun getAudioTrackBufferSizeUs(): Long = C.TIME_UNSET
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) = Unit
        override fun play() = Unit
        override fun handleDiscontinuity() = Unit
        override fun handleBuffer(
            buffer: ByteBuffer,
            presentationTimeUs: Long,
            encodedAccessUnitCount: Int
        ): Boolean {
            buffer.position(buffer.limit())
            return true
        }
        override fun playToEndOfStream() = Unit
        override fun isEnded(): Boolean = false
        override fun hasPendingData(): Boolean = false
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit
        override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) = Unit
        override fun getSkipSilenceEnabled(): Boolean = false
        override fun setAudioAttributes(audioAttributes: androidx.media3.common.AudioAttributes) = Unit
        override fun getAudioAttributes(): androidx.media3.common.AudioAttributes? = null
        override fun setAudioSessionId(audioSessionId: Int) = Unit
        override fun setAuxEffectInfo(auxEffectInfo: androidx.media3.common.AuxEffectInfo) = Unit
        override fun enableTunnelingV21() = Unit
        override fun disableTunneling() = Unit
        override fun setVolume(volume: Float) = Unit
        override fun pause() = Unit
        override fun flush() = Unit
        override fun reset() = Unit
        override fun release() = Unit
    }
}
