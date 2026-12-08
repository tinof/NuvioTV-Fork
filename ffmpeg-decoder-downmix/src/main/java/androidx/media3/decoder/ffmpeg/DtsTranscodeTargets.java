/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * This modified decoder module is distributed with NuvioTV under GPL-3.0-only.
 * See this module's NOTICE.md for provenance details.
 */
package androidx.media3.decoder.ffmpeg;

import androidx.annotation.Nullable;
import androidx.media3.common.MimeTypes;
import java.util.function.BooleanSupplier;

/**
 * Which DTS format the "Transcode AAC to DTS" setting writes for one track. Kept in step with
 * {@code AacToDtsRouting.chooseTarget} in the app, which asks the same sink the same questions.
 */
public final class DtsTranscodeTargets {

  /** No transcode: the track decodes to PCM. */
  public static final int NONE = 0;
  /** DTS core, 1509 kbit/s. */
  public static final int CORE = 1;
  /** DTS-HD Master Audio: the DTS core plus a lossless 24-bit XLL. */
  public static final int HD = 2;
  /** {@link FfmpegAudioRenderer#setDtsTranscodeTargetOverride}: no override. */
  public static final int AUTO = -1;

  // xHE-AAC (USAC). FFmpeg 7.0 has no decoder for it.
  private static final String XHE_AAC_CODECS_PREFIX = "mp4a.40.42";

  private DtsTranscodeTargets() {}

  /**
   * Whether a track is a source the transcode accepts: mono or stereo AAC (not xHE-AAC) or FLAC,
   * not encrypted. A FLAC source above 48 kHz is resampled to 48 kHz; at 48 kHz, DTS-HD MA
   * carries its PCM bit for bit (up to 24 bits).
   */
  public static boolean isSource(
      @Nullable String sampleMimeType, @Nullable String codecs, int channelCount, boolean encrypted) {
    boolean aac = MimeTypes.AUDIO_AAC.equals(sampleMimeType)
        && (codecs == null || !codecs.startsWith(XHE_AAC_CODECS_PREFIX));
    boolean flac = MimeTypes.AUDIO_FLAC.equals(sampleMimeType);
    return (aac || flac) && channelCount >= 1 && channelCount <= 2 && !encrypted;
  }

  /**
   * Picks the target. DTS-HD MA needs the sink to play the DTS-HD transcode format directly (the
   * app's sink answers that only when DTS-HD itself would be opened, not its core) and the HD
   * target to be allowed for the stream. A forced {@link #HD} skips the DTS-HD check but still
   * needs DTS to play at all, so Bluetooth, other speeds, the PCM latch and a policy that denies
   * DTS still give PCM; it also honours a disallowed HD, so a refused HD cannot loop.
   *
   * @param enabled The setting is on.
   * @param eligible The track is a source the transcode accepts ({@link #isSource}).
   * @param hdAllowed DTS-HD MA may be written (the renderer switch and the stream's step-down).
   * @param override {@link #AUTO}, {@link #CORE} or {@link #HD}.
   * @param hdDirect Whether the sink plays the DTS-HD transcode format directly.
   * @param coreDirect Whether the sink plays the DTS core format directly.
   */
  public static int choose(
      boolean enabled,
      boolean eligible,
      boolean hdAllowed,
      int override,
      BooleanSupplier hdDirect,
      BooleanSupplier coreDirect) {
    if (!enabled || !eligible) {
      return NONE;
    }
    boolean hdPossible = hdAllowed && override != CORE;
    if (hdPossible
        && (override == HD ? coreDirect.getAsBoolean() || hdDirect.getAsBoolean()
            : hdDirect.getAsBoolean())) {
      return HD;
    }
    return coreDirect.getAsBoolean() ? CORE : NONE;
  }
}
