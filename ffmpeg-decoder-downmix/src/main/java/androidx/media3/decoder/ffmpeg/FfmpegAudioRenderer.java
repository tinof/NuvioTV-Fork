/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * This modified decoder module is distributed with NuvioTV under GPL-3.0-only.
 * It is based on AndroidX Media3 decoder_ffmpeg; the original Apache-2.0 notice
 * is preserved below. Additional downmix behavior was adapted from Kodi
 * (GPL-2.0-or-later). See this module's NOTICE.md for provenance details.
 */
/*
 * Copyright (C) 2016 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.decoder.ffmpeg;

import static com.google.common.base.Preconditions.checkNotNull;

import android.os.Handler;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.TraceUtil;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DecoderAudioRenderer;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.source.MediaSource;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Decodes and renders audio using FFmpeg. */
@UnstableApi
public final class FfmpegAudioRenderer extends DecoderAudioRenderer<FfmpegAudioDecoder> {

  private static final String TAG = "FfmpegAudioRenderer";

  /** The number of input and output buffers. */
  private static final int NUM_BUFFERS = 16;

  /** The default input buffer size. */
  private static final int DEFAULT_INPUT_BUFFER_SIZE = 960 * 6;

  /** DTS core and DTS-HD MA output of "Transcode AAC to DTS" (AAC and FLAC): always 48 kHz. */
  public static final int DTS_SAMPLE_RATE = 48_000;

  /**
   * {@link Format#id} of {@link #dtsHdOutputFormat}. Media3 says a sink plays DTS-HD directly
   * when the output takes only DTS (it then opens the core); the app's sink recognises this id
   * and answers for DTS-HD itself, so the transcode never writes DTS-HD that plays as its core.
   */
  public static final String DTS_HD_TRANSCODE_FORMAT_ID = "nuvio:aac-dts-hd-transcode";

  private volatile int userCenterMixLevelDb;
  @Nullable private volatile String requestedOutputLayoutName;
  private volatile int requestedOutputChannelCount;
  private volatile boolean downmixNormalizationEnabled;
  @Nullable private volatile FfmpegAudioDecoder activeDecoder;
  private volatile boolean rendererEnabled;
  private volatile boolean downmixActive;
  private volatile boolean forceOpticalPassthrough;
  private volatile Set<String> deniedTranscodeMimes = Collections.emptySet();
  private volatile boolean transcodeAacToDts;
  // Off by default: an app that does not know about DTS-HD MA gets today's DTS core transcode.
  private volatile boolean transcodeAacToDtsHd;
  // Off by default: an app that does not know about 5.1 keeps its own path for it.
  private volatile boolean dtsTranscodeSurround;
  private volatile int dtsTranscodeTargetOverride = DtsTranscodeTargets.AUTO;

  public FfmpegAudioRenderer() {
    this(/* eventHandler= */ null, /* eventListener= */ null);
  }

  /**
   * Creates a new instance.
   *
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioProcessors Optional {@link AudioProcessor}s that will process audio before output.
   */
  public FfmpegAudioRenderer(
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioProcessor... audioProcessors) {
    this(
        eventHandler,
        eventListener,
        new DefaultAudioSink.Builder().setAudioProcessors(audioProcessors).build());
  }

  /**
   * Creates a new instance.
   *
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioSink The sink to which audio will be output.
   */
  public FfmpegAudioRenderer(
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioSink audioSink) {
    super(eventHandler, eventListener, audioSink);
  }

  @Override
  public String getName() {
    return TAG;
  }

  @Override
  protected void onEnabled(boolean joining, boolean mayRenderStartOfStream)
      throws ExoPlaybackException {
    super.onEnabled(joining, mayRenderStartOfStream);
    rendererEnabled = true;
  }

  @Override
  protected void onDisabled() {
    try {
      super.onDisabled();
    } finally {
      rendererEnabled = false;
      downmixActive = false;
      activeDecoder = null;
    }
  }

  @Override
  protected @C.FormatSupport int supportsFormatInternal(Format format) {
    String mimeType = checkNotNull(format.sampleMimeType);
    if (!FfmpegLibrary.isAvailable() || !MimeTypes.isAudio(mimeType)) {
      return C.FORMAT_UNSUPPORTED_TYPE;
    }
    if (!FfmpegLibrary.supportsFormat(mimeType)) {
      return C.FORMAT_UNSUPPORTED_SUBTYPE;
    }
    if (forceOpticalPassthrough && MimeTypes.AUDIO_AC3.equals(mimeType)) {
      return C.FORMAT_UNSUPPORTED_SUBTYPE;
    }
    boolean transcodeToDts = dtsTranscodeTarget(format) != DtsTranscodeTargets.NONE;
    boolean transcodeToAc3 = !transcodeToDts && shouldTranscodeToAc3(format, mimeType);

    if (!transcodeToDts && !transcodeToAc3
        && (format.channelCount <= 0 || format.sampleRate <= 0)) {
      return format.cryptoType == C.CRYPTO_TYPE_NONE
          ? C.FORMAT_HANDLED
          : C.FORMAT_UNSUPPORTED_DRM;
    }
    boolean supportsConfiguredOutput;
    if (transcodeToDts) {
      supportsConfiguredOutput = true;
    } else if (transcodeToAc3) {
      supportsConfiguredOutput = sinkSupportsFormat(ac3OutputFormat(format));
    } else {
      int outputChannelCount = resolveOutputChannelCount(format.channelCount);
      boolean shouldRequestDownmix = shouldRequestDownmix(format.channelCount, outputChannelCount);
      @C.PcmEncoding int outputEncoding =
          shouldRequestDownmix ? C.ENCODING_PCM_FLOAT : C.ENCODING_PCM_16BIT;
      supportsConfiguredOutput = sinkSupportsFormat(format, outputEncoding, outputChannelCount);
    }
    if (!supportsConfiguredOutput) {
      return C.FORMAT_UNSUPPORTED_SUBTYPE;
    }
    if (format.cryptoType != C.CRYPTO_TYPE_NONE) {
      return C.FORMAT_UNSUPPORTED_DRM;
    }
    return C.FORMAT_HANDLED;
  }

  @Override
  public @AdaptiveSupport int supportsMixedMimeTypeAdaptation() {
    return ADAPTIVE_NOT_SEAMLESS;
  }

  @Override
  protected FfmpegAudioDecoder createDecoder(Format format, @Nullable CryptoConfig cryptoConfig)
      throws FfmpegDecoderException {
    TraceUtil.beginSection("createFfmpegAudioDecoder");
    String mimeType = checkNotNull(format.sampleMimeType);
    int dtsTarget = dtsTranscodeTarget(format);
    boolean transcodeToDts = dtsTarget != DtsTranscodeTargets.NONE;
    boolean transcodeToAc3 = !transcodeToDts && shouldTranscodeToAc3(format, mimeType);
    int initialInputBufferSize =
        format.maxInputSize != Format.NO_VALUE ? format.maxInputSize : DEFAULT_INPUT_BUFFER_SIZE;
    @C.PcmEncoding int outputEncoding;
    int nativeOutputChannelCount;
    @Nullable String outputLayoutName;
    if (transcodeToDts) {
      outputEncoding =
          dtsTarget == DtsTranscodeTargets.HD ? C.ENCODING_DTS_HD : C.ENCODING_DTS;
      // 6 makes the native side write 5.1, the layout the sink was asked for; 0 is mono or stereo.
      nativeOutputChannelCount =
          DtsTranscodeTargets.isSurround(format.channelCount) ? format.channelCount : 0;
      outputLayoutName = null;
      downmixActive = false;
    } else if (transcodeToAc3) {
      outputEncoding = C.ENCODING_AC3;
      nativeOutputChannelCount = 6;
      outputLayoutName = "5.1";
      downmixActive = false;
    } else {
      int outputChannelCount = resolveOutputChannelCount(format.channelCount);
      boolean shouldRequestDownmix = shouldRequestDownmix(format.channelCount, outputChannelCount);
      outputEncoding = shouldRequestDownmix ? C.ENCODING_PCM_FLOAT : C.ENCODING_PCM_16BIT;
      outputLayoutName = shouldRequestDownmix ? requestedOutputLayoutName : null;
      nativeOutputChannelCount = shouldRequestDownmix ? outputChannelCount : 0;
      downmixActive = shouldRequestDownmix;
    }
    FfmpegAudioDecoder decoder =
        new FfmpegAudioDecoder(
            format,
            NUM_BUFFERS,
            NUM_BUFFERS,
            initialInputBufferSize,
            nativeOutputChannelCount,
            outputLayoutName,
            outputEncoding);
    decoder.setUserCenterMixLevelDb(userCenterMixLevelDb);
    decoder.setDownmixNormalizationEnabled(downmixNormalizationEnabled);
    decoder.setStreamOffsetUs(getStreamOffsetUs());
    activeDecoder = decoder;
    TraceUtil.endSection();
    return decoder;
  }

  @Override
  protected Format getOutputFormat(FfmpegAudioDecoder decoder) {
    checkNotNull(decoder);
    int encoding = decoder.getEncoding();
    if (encoding == C.ENCODING_DTS_HD) {
      // 5.1 or stereo (a mono source is written as dual mono). No codecs string: Media3 maps
      // audio/vnd.dts.hd to ENCODING_DTS_HD whatever it says. Marked like the query, so the
      // app's sink knows the transcode from a real DTS-HD track when it configures.
      return dtsHdOutputFormat(decoder.getChannelCount())
          .buildUpon()
          .setSampleRate(decoder.getSampleRate())
          .build();
    }
    if (encoding == C.ENCODING_DTS) {
      // A mono DTS bitstream still opens a stereo AudioTrack: passthrough bytes are opaque to the
      // track, and a stereo mask is one every HDMI DTS profile lists.
      return new Format.Builder()
          .setSampleMimeType(MimeTypes.AUDIO_DTS)
          .setChannelCount(2)
          .setSampleRate(decoder.getSampleRate())
          .build();
    }
    if (encoding == C.ENCODING_AC3) {
      return new Format.Builder()
          .setSampleMimeType(MimeTypes.AUDIO_AC3)
          .setChannelCount(decoder.getChannelCount())
          .setSampleRate(decoder.getSampleRate())
          .build();
    }
    return new Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setChannelCount(decoder.getChannelCount())
        .setSampleRate(decoder.getSampleRate())
        .setPcmEncoding(encoding)
        .build();
  }

  /** Sets the center-mix offset in dB relative to FFmpeg metadata or the default (-3 dB). */
  public void setCenterMixLevelDb(int centerMixLevelDb) {
    userCenterMixLevelDb = centerMixLevelDb;
    @Nullable FfmpegAudioDecoder decoder = activeDecoder;
    if (decoder != null) {
      decoder.setUserCenterMixLevelDb(centerMixLevelDb);
    }
  }

  /** Sets the desired FFmpeg output layout used for explicit downmix decisions. */
  public void setAudioOutputChannels(@Nullable String outputLayoutName, int outputChannelCount) {
    requestedOutputLayoutName = outputLayoutName;
    requestedOutputChannelCount = outputChannelCount;
  }

  /** Sets whether downmix normalization should be enabled. */
  public void setDownmixNormalizationEnabled(boolean downmixNormalizationEnabled) {
    this.downmixNormalizationEnabled = downmixNormalizationEnabled;
    @Nullable FfmpegAudioDecoder decoder = activeDecoder;
    if (decoder != null) {
      decoder.setDownmixNormalizationEnabled(downmixNormalizationEnabled);
    }
  }

  @Override
  protected void onStreamChanged(
      Format[] formats,
      long startPositionUs,
      long offsetUs,
      MediaSource.MediaPeriodId mediaPeriodId)
      throws ExoPlaybackException {
    super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
    @Nullable FfmpegAudioDecoder decoder = activeDecoder;
    if (decoder != null) {
      decoder.setStreamOffsetUs(offsetUs);
    }
  }

  public void setForceOpticalPassthrough(boolean enabled) {
    this.forceOpticalPassthrough = enabled;
  }

  /**
   * Sets whether mono and stereo AAC and FLAC are encoded to DTS (48 kHz) when the sink can play
   * DTS: DTS-HD Master Audio when {@link #setTranscodeAacToDtsHd} allows it and the sink plays
   * DTS-HD, else the DTS core at 1509 kbit/s.
   */
  public void setTranscodeAacToDts(boolean enabled) {
    this.transcodeAacToDts = enabled;
  }

  /**
   * Sets whether the transcode may write DTS-HD Master Audio (the DTS core plus a lossless 24-bit
   * XLL; mono as dual mono). Off by default. The app turns it off for a stream whose DTS-HD
   * output was refused, so the next attempt writes the core.
   */
  public void setTranscodeAacToDtsHd(boolean allowed) {
    this.transcodeAacToDtsHd = allowed;
  }

  /**
   * Sets whether 5.1 AAC and FLAC take the transcode too. Off by default. They go out as 5.1
   * DTS-HD Master Audio or not at all: without DTS-HD output they keep the PCM path. The app's
   * sink is given the same value, so both renderers agree on who takes the track.
   */
  public void setDtsTranscodeSurround(boolean allowed) {
    this.dtsTranscodeSurround = allowed;
  }

  /**
   * Forces the transcode target for testing: {@link DtsTranscodeTargets#CORE}, {@link
   * DtsTranscodeTargets#HD} (skips the DTS-HD capability check, still needs DTS), or {@link
   * DtsTranscodeTargets#AUTO}.
   */
  public void setDtsTranscodeTargetOverride(int target) {
    this.dtsTranscodeTargetOverride = target;
  }

  public void setDeniedTranscodeMimes(@Nullable Set<String> mimeTypes) {
    deniedTranscodeMimes =
        mimeTypes == null || mimeTypes.isEmpty()
            ? Collections.<String>emptySet()
            : Collections.unmodifiableSet(new HashSet<>(mimeTypes));
  }

  /** Returns whether this renderer is the active playback path for FFmpeg downmix + center mix. */
  public boolean isCenterMixActive() {
    return rendererEnabled && activeDecoder != null && downmixActive;
  }

  /** Returns whether this renderer is the active playback path for FFmpeg audio decoding. */
  public boolean isAudioPathActive() {
    return rendererEnabled && activeDecoder != null;
  }

  // Read activeDecoder once: other threads call these while onDisabled() clears it.
  public boolean isTranscodingToAc3() {
    @Nullable FfmpegAudioDecoder decoder = activeDecoder;
    return rendererEnabled && decoder != null && decoder.getEncoding() == C.ENCODING_AC3;
  }

  /** Whether the active decoder transcodes to DTS: the core or DTS-HD MA. */
  public boolean isTranscodingToDts() {
    return getDtsTranscodeTarget() != DtsTranscodeTargets.NONE;
  }

  public boolean isTranscodingToDtsHd() {
    return getDtsTranscodeTarget() == DtsTranscodeTargets.HD;
  }

  /** The active decoder's {@link DtsTranscodeTargets} value. */
  public int getDtsTranscodeTarget() {
    @Nullable FfmpegAudioDecoder decoder = activeDecoder;
    if (!rendererEnabled || decoder == null) {
      return DtsTranscodeTargets.NONE;
    }
    switch (decoder.getEncoding()) {
      case C.ENCODING_DTS_HD:
        return DtsTranscodeTargets.HD;
      case C.ENCODING_DTS:
        return DtsTranscodeTargets.CORE;
      default:
        return DtsTranscodeTargets.NONE;
    }
  }

  /**
   * Channels in the DTS bitstream being written: 1 or 2 for the core, 6 for DTS-HD MA of a 5.1
   * source and else 2 (dual mono for a mono source), 0 when not transcoding to DTS.
   */
  public int getDtsTranscodeChannelCount() {
    @Nullable FfmpegAudioDecoder decoder = activeDecoder;
    if (!rendererEnabled || decoder == null) {
      return 0;
    }
    int encoding = decoder.getEncoding();
    return encoding == C.ENCODING_DTS || encoding == C.ENCODING_DTS_HD
        ? decoder.getChannelCount()
        : 0;
  }

  /** Mono, stereo or 5.1 AAC or FLAC that the DTS transcode accepts; see {@link DtsTranscodeTargets#isSource}. */
  public static boolean isDtsTranscodeSource(Format format) {
    return DtsTranscodeTargets.isSource(
        format.sampleMimeType,
        format.codecs,
        format.channelCount,
        format.cryptoType != C.CRYPTO_TYPE_NONE);
  }

  /** The sink format of the DTS transcode. */
  public static Format dtsOutputFormat() {
    return new Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_DTS)
        .setChannelCount(2)
        .setSampleRate(DTS_SAMPLE_RATE)
        .build();
  }

  /**
   * The sink format of the DTS-HD MA transcode of a source with this many channels, marked with
   * {@link #DTS_HD_TRANSCODE_FORMAT_ID}. 5.1 says 6 channels, as a real 5.1 DTS-HD track does:
   * its units need the 8-channel HDMI carrier, which the app's sink picks from this count.
   */
  public static Format dtsHdOutputFormat(int sourceChannelCount) {
    return new Format.Builder()
        .setId(DTS_HD_TRANSCODE_FORMAT_ID)
        .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
        .setChannelCount(DtsTranscodeTargets.hdChannelCount(sourceChannelCount))
        .setSampleRate(DTS_SAMPLE_RATE)
        .build();
  }

  /**
   * Returns whether the renderer's {@link AudioSink} supports the PCM format that will be output
   * from the decoder for the given input format and requested output encoding.
   */
  private boolean sinkSupportsFormat(
      Format inputFormat, @C.PcmEncoding int pcmEncoding, int channelCount) {
    if (channelCount <= 0 || inputFormat.sampleRate <= 0) {
      return false;
    }
    return sinkSupportsFormat(Util.getPcmFormat(pcmEncoding, channelCount, inputFormat.sampleRate));
  }

  // getSinkFormatSupport, not sinkSupportsFormat: the app's sink applies Bluetooth, speed and the
  // passthrough policy in getFormatSupport only, and MediaCodec's decline asks the same question.
  private int dtsTranscodeTarget(Format format) {
    boolean surround = DtsTranscodeTargets.isSurround(format.channelCount);
    // A track already sent on as Dolby Digital 5.1 (setDeniedTranscodeMimes) stays on that path.
    boolean surroundAllowed =
        dtsTranscodeSurround && !deniedTranscodeMimes.contains(format.sampleMimeType);
    return DtsTranscodeTargets.choose(
        transcodeAacToDts,
        isDtsTranscodeSource(format) && (!surround || surroundAllowed),
        transcodeAacToDtsHd,
        /* coreAllowed= */ !surround,
        dtsTranscodeTargetOverride,
        () -> getSinkFormatSupport(dtsHdOutputFormat(format.channelCount))
            == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY,
        () -> getSinkFormatSupport(dtsOutputFormat()) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY);
  }

  // Both sink questions. getSinkFormatSupport, as for DTS: sinkSupportsFormat skips the app sink's
  // speed, Bluetooth, passthrough-policy and PCM-latch checks. sinkSupportsFormat too: the app sink
  // claims AC-3 for denied formats whatever the platform says, and supportsFormatInternal re-checks
  // the AC-3 output with sinkSupportsFormat, so without it the renderer would drop the track.
  private boolean shouldTranscodeToAc3(Format format, String mimeType) {
    return Ac3TranscodeDecision.shouldTranscode(
        mimeType,
        format.channelCount,
        forceOpticalPassthrough,
        deniedTranscodeMimes.contains(mimeType),
        () -> {
          Format ac3 = ac3OutputFormat(format);
          return sinkSupportsFormat(ac3)
              && getSinkFormatSupport(ac3) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY;
        });
  }

  // Must stay in step with ac3TargetSampleRate in ffmpeg_jni.cc.
  public static int ac3SampleRate(int inputSampleRate) {
    if (inputSampleRate == 32000 || inputSampleRate == 44100 || inputSampleRate == 48000) {
      return inputSampleRate;
    }
    return inputSampleRate > 0 && inputSampleRate % 44100 == 0 ? 44100 : 48000;
  }

  public static int ac3TrailingSilenceSamples(int queuedSamples, int frameSize) {
    if (frameSize <= 0 || queuedSamples <= 0) {
      return 0;
    }
    int remainder = queuedSamples % frameSize;
    if (remainder == 0) {
      return 0;
    }
    return frameSize - remainder;
  }

  public static long ac3FrameDurationUs(int frameSamples, int sampleRate) {
    if (frameSamples <= 0 || sampleRate <= 0) {
      return 0L;
    }
    return frameSamples * 1_000_000L / sampleRate;
  }

  private static Format ac3OutputFormat(Format inputFormat) {
    return new Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_AC3)
        .setChannelCount(6)
        .setSampleRate(ac3SampleRate(inputFormat.sampleRate))
        .build();
  }

  private int resolveOutputChannelCount(int inputChannelCount) {
    if (inputChannelCount <= 0) {
      return inputChannelCount;
    }
    int configuredChannelCount = requestedOutputChannelCount;
    if (configuredChannelCount <= 0 || configuredChannelCount >= inputChannelCount) {
      return inputChannelCount;
    }
    return configuredChannelCount;
  }

  private boolean shouldRequestDownmix(int inputChannelCount, int outputChannelCount) {
    return requestedOutputChannelCount > 0 && outputChannelCount < inputChannelCount;
  }
}
