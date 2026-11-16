import com.nuvio.tv.core.player.DolbyVisionBaseLayerPolicy
    @Test
    fun `native fel on the amlogic dual-layer port reads dolby vision`() {
        // The box lists a MediaCodec DV decoder; the FEL port is not in that list.
        val known = setOf("c2.amlogic.dolby-vision.dvhe.decoder")
        for (decoder in listOf("amstream_dves_hevc", "amstream_dves_hevc.sideband")) {
            assertEquals(
                "Dolby Vision",
                friendlyVideoHdrType(
                    MimeTypes.VIDEO_DOLBY_VISION,
                    C.COLOR_TRANSFER_ST2084,
                    "NATIVE_FEL",
                    false,
                    DolbyVisionBaseLayerPolicy.isDolbyVisionDecoderName(decoder, known)
                )
            )
        }
    }

