package com.nuvio.tv.core.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.audio.AudioSink
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.*
import org.junit.Test

/** Executes the renderer shipped in app/libs, not a duplicate policy implementation. */
class FfmpegForkRoutingTest {
    // A sink that plays AC-3: the denied-codec path also asks the sink before transcoding.
    private fun renderer(sinkTakesAc3: Boolean = true): FfmpegAudioRenderer {
        val sink = mockk<AudioSink>(relaxed = true)
        every { sink.supportsFormat(any()) } answers { sinkTakesAc3 }
        every { sink.getFormatSupport(any()) } answers {
            if (sinkTakesAc3) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED
        }
        return FfmpegAudioRenderer(null, null, sink)
    }
    private fun transcodes(renderer: FfmpegAudioRenderer, mime: String, channels: Int): Boolean {
        val method = FfmpegAudioRenderer::class.java.getDeclaredMethod(
            "shouldTranscodeToAc3", Format::class.java, String::class.java
        )
        method.isAccessible = true
        val format = Format.Builder().setSampleMimeType(mime).setChannelCount(channels).setSampleRate(48_000).build()
        return method.invoke(renderer, format, mime) as Boolean
    }
    @Test fun emptyDeniedSetLeavesLosslessFormatsOnTheirExistingPath() {
        val renderer = renderer()
        for (mime in listOf(MimeTypes.AUDIO_TRUEHD, MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD)) {
            assertFalse(transcodes(renderer, mime, 8))
        }
    }
    @Test fun deniedSetIsMimeSpecificAndCopied() {
        val renderer = renderer()
        val denied = mutableSetOf(MimeTypes.AUDIO_TRUEHD)
        renderer.setDeniedTranscodeMimes(denied)
        denied.clear()
        assertTrue(transcodes(renderer, MimeTypes.AUDIO_TRUEHD, 8))
        assertFalse(transcodes(renderer, MimeTypes.AUDIO_DTS_HD, 8))
        renderer.setDeniedTranscodeMimes(emptySet())
        assertFalse(transcodes(renderer, MimeTypes.AUDIO_TRUEHD, 8))
    }
    @Test fun opticalModePreservesNativeAc3AndStereoAac() {
        val renderer = renderer()
        renderer.setForceOpticalPassthrough(true)
        assertFalse(transcodes(renderer, MimeTypes.AUDIO_AC3, 6))
        assertFalse(transcodes(renderer, MimeTypes.AUDIO_AAC, 2))
        assertTrue(transcodes(renderer, MimeTypes.AUDIO_AAC, 6))
        assertTrue(transcodes(renderer, MimeTypes.AUDIO_TRUEHD, 2))
    }
    @Test fun deniedCodecIsNotTranscodedWhenTheOutputCannotTakeAc3() {
        val renderer = renderer(sinkTakesAc3 = false)
        renderer.setDeniedTranscodeMimes(setOf(MimeTypes.AUDIO_TRUEHD))
        assertFalse(transcodes(renderer, MimeTypes.AUDIO_TRUEHD, 8))
    }
    // The two sink questions can disagree: the app's sink answers getFormatSupport with its speed,
    // Bluetooth, passthrough-policy and PCM-latch checks, and claims AC-3 for denied formats.
    // Only the FFmpeg module of this repo asks both (Q6.7); the prebuilt AAR CI links does not.
    private fun splitSinkRenderer(supportsAc3: Boolean, formatSupport: Int): FfmpegAudioRenderer {
        val sink = mockk<AudioSink>(relaxed = true)
        every { sink.supportsFormat(any()) } answers { supportsAc3 }
        every { sink.getFormatSupport(any()) } answers { formatSupport }
        return FfmpegAudioRenderer(null, null, sink).also {
            it.setDeniedTranscodeMimes(setOf(MimeTypes.AUDIO_DTS))
        }
    }
    private fun assumeModuleRenderer() {
        val linked = runCatching { Class.forName("androidx.media3.decoder.ffmpeg.Ac3TranscodeDecision") }.isSuccess
        org.junit.Assume.assumeTrue("needs the local ffmpeg-decoder-downmix module", linked)
    }
    @Test fun deniedCodecStaysOffAc3WhenTheSinkPolicyDeniesIt() {
        assumeModuleRenderer()
        val renderer = splitSinkRenderer(supportsAc3 = true, formatSupport = AudioSink.SINK_FORMAT_UNSUPPORTED)
        assertFalse(transcodes(renderer, MimeTypes.AUDIO_DTS, 6))
    }
    @Test fun deniedCodecStaysOffAc3WhenOnlyTheSinkClaimsIt() {
        assumeModuleRenderer()
        val renderer = splitSinkRenderer(supportsAc3 = false, formatSupport = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY)
        assertFalse(transcodes(renderer, MimeTypes.AUDIO_DTS, 6))
    }
    @Test fun deniedCodecTakesAc3WhenBothSinkQuestionsAgree() {
        assumeModuleRenderer()
        val renderer = splitSinkRenderer(supportsAc3 = true, formatSupport = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY)
        assertTrue(transcodes(renderer, MimeTypes.AUDIO_DTS, 6))
    }
    @Test fun unknownChannelCountCanUseDeniedCodecTranscode() {
        val renderer = renderer()
        renderer.setDeniedTranscodeMimes(setOf(MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_AC3))
        assertTrue(transcodes(renderer, MimeTypes.AUDIO_DTS, -1))
        assertFalse(transcodes(renderer, MimeTypes.AUDIO_AC3, -1))
    }
}
