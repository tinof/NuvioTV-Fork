/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package androidx.media3.decoder.ffmpeg;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.MimeTypes;
import java.util.function.BooleanSupplier;
import org.junit.Test;

public final class Ac3TranscodeDecisionTest {

  /** A sink whose policy plays AC-3 directly or not, counting how often it is asked. */
  private static final class Sink implements BooleanSupplier {
    final boolean ac3Direct;
    int asked;

    Sink(boolean ac3Direct) {
      this.ac3Direct = ac3Direct;
    }

    @Override
    public boolean getAsBoolean() {
      asked++;
      return ac3Direct;
    }
  }

  private static boolean decide(
      String mime, int channels, boolean force, boolean denied, Sink sink) {
    return Ac3TranscodeDecision.shouldTranscode(mime, channels, force, denied, sink);
  }

  @Test
  public void deniedDts_sinkPolicyDeniesAc3_staysOffAc3() {
    Sink sink = new Sink(false);
    assertFalse(decide(MimeTypes.AUDIO_DTS, 6, false, true, sink));
    assertEquals(1, sink.asked);
  }

  @Test
  public void deniedDts_sinkPlaysAc3_transcodes() {
    Sink sink = new Sink(true);
    assertTrue(decide(MimeTypes.AUDIO_DTS, 6, false, true, sink));
    assertEquals(1, sink.asked);
  }

  @Test
  public void deniedTrueHd_followsTheSink() {
    assertTrue(decide(MimeTypes.AUDIO_TRUEHD, 8, false, true, new Sink(true)));
    assertFalse(decide(MimeTypes.AUDIO_TRUEHD, 8, false, true, new Sink(false)));
  }

  @Test
  public void deniedStereoDts_isEligibleAndFollowsTheSink() {
    assertTrue(decide(MimeTypes.AUDIO_DTS, 2, false, true, new Sink(true)));
    assertFalse(decide(MimeTypes.AUDIO_DTS, 2, false, true, new Sink(false)));
  }

  @Test
  public void forceAc3_transcodesWithoutAskingTheSink() {
    Sink sink = new Sink(false);
    assertTrue(decide(MimeTypes.AUDIO_DTS, 6, true, false, sink));
    assertEquals(0, sink.asked);
  }

  @Test
  public void ac3Input_neverTranscodes_evenWhenForced() {
    Sink sink = new Sink(true);
    assertFalse(decide(MimeTypes.AUDIO_AC3, 6, true, true, sink));
    assertFalse(decide(MimeTypes.AUDIO_AC3, 6, false, true, sink));
    assertEquals(0, sink.asked);
  }

  @Test
  public void deniedStereoAac_isNotEligible() {
    Sink sink = new Sink(true);
    assertFalse(decide(MimeTypes.AUDIO_AAC, 2, false, true, sink));
    assertEquals(0, sink.asked);
  }

  @Test
  public void notDenied_doesNotAskTheSink() {
    Sink sink = new Sink(true);
    assertFalse(decide(MimeTypes.AUDIO_DTS, 6, false, false, sink));
    assertEquals(0, sink.asked);
  }

  @Test
  public void unknownChannelCount_deniedAndPlayable_transcodes() {
    assertTrue(decide(MimeTypes.AUDIO_AAC, 0, false, true, new Sink(true)));
    assertTrue(decide(MimeTypes.AUDIO_AAC, -1, false, true, new Sink(true)));
  }
}
