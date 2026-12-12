/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package androidx.media3.decoder.ffmpeg;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.MimeTypes;
import org.junit.Test;

public final class DtsTranscodeSourceTest {

  @Test
  public void monoAndStereoAacAndFlacAreSources() {
    assertTrue(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_AAC, "mp4a.40.2", 2, false));
    assertTrue(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_AAC, null, 1, false));
    assertTrue(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_FLAC, null, 2, false));
    assertTrue(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_FLAC, null, 1, false));
  }

  @Test
  public void fivePointOneAacAndFlacAreSources() {
    assertTrue(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_AAC, "mp4a.40.2", 6, false));
    assertTrue(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_FLAC, null, 6, false));
    assertFalse(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_AAC, "mp4a.40.42", 6, false));
    assertFalse(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_AAC, "mp4a.40.2", 6, true));
  }

  @Test
  public void otherLayoutsEncryptedXheAacAndOtherCodecsAreNot() {
    for (int channels : new int[] {0, 3, 4, 5, 7, 8}) {
      assertFalse(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_AAC, null, channels, false));
      assertFalse(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_FLAC, null, channels, false));
    }
    assertFalse(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_FLAC, null, -1, false));
    assertFalse(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_FLAC, null, 2, true));
    assertFalse(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_AAC, "mp4a.40.42", 2, false));
    assertFalse(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_OPUS, null, 2, false));
    assertFalse(DtsTranscodeTargets.isSource(MimeTypes.AUDIO_ALAC, null, 2, false));
    assertFalse(DtsTranscodeTargets.isSource(null, null, 2, false));
  }
}
