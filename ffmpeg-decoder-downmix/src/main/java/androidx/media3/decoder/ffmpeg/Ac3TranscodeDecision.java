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
 * Whether the renderer sends one track on as Dolby Digital (AC-3): for Force AC-3, or for a
 * surround track whose format the output denies ({@link FfmpegAudioRenderer#setDeniedTranscodeMimes}).
 */
public final class Ac3TranscodeDecision {

  private Ac3TranscodeDecision() {}

  /**
   * @param denied whether the app listed the track's MIME type as denied by the output
   * @param ac3PlaysDirectly whether the sink plays AC-3 directly; asked only for a denied, eligible
   *     track that is not forced, so the sink's speed, Bluetooth, passthrough policy and PCM latch
   *     decide that case
   */
  public static boolean shouldTranscode(
      @Nullable String mimeType,
      int channelCount,
      boolean forceOptical,
      boolean denied,
      BooleanSupplier ac3PlaysDirectly) {
    if (MimeTypes.AUDIO_AC3.equals(mimeType)) {
      return false;
    }
    boolean isDtsOrTrueHd = MimeTypes.AUDIO_DTS.equals(mimeType)
        || MimeTypes.AUDIO_DTS_HD.equals(mimeType)
        || MimeTypes.AUDIO_TRUEHD.equals(mimeType);
    boolean eligible = channelCount > 2 || channelCount <= 0 || isDtsOrTrueHd;
    if (!eligible) {
      return false;
    }
    if (forceOptical) {
      return true;
    }
    return denied && ac3PlaysDirectly.getAsBoolean();
  }
}
