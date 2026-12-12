# Host test of the transcode path

`host_jni_test.cc` compiles `src/main/jni/ffmpeg_jni.cc` unchanged on macOS and calls its JNI entry
points through a fake `JNIEnv`, in the order `FfmpegAudioDecoder.decode()` calls them. The AAC
and FLAC decoders, the resampler, the FIFO, dcaenc and the end-of-stream flush are the JNI's own
code; the driver only feeds ADTS AAC packets (headers stripped, the AudioSpecificConfig as extra
data, as from MP4) or, with `--codec flac`, FLAC frames from a packet file that `check.py` writes
(the 34-byte STREAMINFO as extra data, as `FfmpegAudioDecoder` passes it), and records two things
from outside:

- the output of every decode call, split into access units;
- every frame the JNI sends to the DTS encoder (the oracle). `avcodec_send_frame` is renamed for the
  JNI translation unit only, so the recording sits between the JNI and libavcodec.

`check.py` makes the inputs with Homebrew FFmpeg, runs the cases and decodes the outputs with
`-xerror -err_detect crccheck+explode`.

## Build and run

Needs a host FFmpeg n9.1 tree (the version the app links):

```sh
git clone --depth 1 --branch n9.1 https://git.ffmpeg.org/ffmpeg.git ffmpeg-n9.1-host
cd ffmpeg-n9.1-host
./configure --disable-everything --disable-programs --disable-doc --disable-vulkan \
  --enable-encoder=dca --enable-decoder=dca,aac,flac --enable-swresample
make libavcodec/libavcodec.a libavutil/libavutil.a libswresample/libswresample.a
```

Then, with Homebrew `ffmpeg-full` installed:

```sh
FFMPEG_HOST_DIR=<that tree> ./run.sh [work dir]   # ends with "ALL HOST CHECKS PASSED"
```

The driver is built with ASan and UBSan. The C sources in `src/main/jni/dcaxll/` are compiled with
the JNI's own flags (`-std=c17 -Wall -Wextra -Wpedantic -Werror`).

## Cases

DTS core target (`TRANSCODE_TARGET_DTS`), 48 kHz stereo and mono, 44.1 kHz stereo:

- every core frame is 2012 bytes (dcaenc at 1509 kbit/s);
- the encoded-sample count moves by 512 per emitted unit, and only then;
- dcaenc's pre-roll packet is dropped and one zero frame at the end of stream brings out the last
  real frame: units = frames sent - 1;
- alignment: the decoded core peaks at the sample where the PCM sent to the encoder peaks (an
  impulse at 10000), not 512 later, and its SNR is highest without a lag;
- end of stream with the last-sample flag: every input sample is in the output; without the flag the
  loss stays within 1131 samples (FIFO remainder, resampler, held frame);
- reset (a seek): the frame held before the reset is dropped, and after it the pre-roll is dropped
  again, so both halves decode aligned;
- seek discard: the driver plays FfmpegAudioDecoder's part (SimpleDecoder's skip by input time, the
  TranscodeClock stamps, `unitsBefore`) and passes the count to `ffmpegDecode`. With the target on a
  packet boundary the accepted packet's first unit (held from the packet before, 10.67 ms early) is
  dropped; with the target inside a unit the straddling unit goes too. Either way the output starts
  with the first unit at or after the target, the dropped units still count as encoded samples, and
  the cut stream decodes aligned (bit-exact XLL for DTS-HD MA).

DTS-HD MA target (`TRANSCODE_TARGET_DTS_HD`), 48 kHz stereo and mono, 44.1 kHz stereo, and full-scale
square waves whose AAC decode clips:

- the same unit, alignment, end-of-stream and reset checks, on the core inside the HD units
  (decoded with `-core_only 1`);
- every unit is core + ExSS, probes as `DTS-HD MA`, 2 channels, and is at most
  `DCAXLL_MAX_UNIT_BYTES_24(2, 2012)` = 5447 bytes;
- the XLL decodes bit-exactly to the PCM sent to the core encoder, which carries 24-bit values
  (low 8 bits zero); after a reset too;
- no writer errors and nothing clamped by the writer, also on clipping input;
- a mono source gives dual mono: L == R bit for bit; a stereo source keeps L and R apart;
- the decoder reports 48000 Hz and 2 channels.

FLAC sources (`run_flac`), both targets: 16-bit 44.1 kHz stereo with 4096-sample blocks, 24-bit
48 kHz stereo with 32768-sample blocks (64 units from one packet, so the DTS-HD MA output buffer
grows), and 16-bit 48 kHz mono:

- the unit count, the 2012-byte cores and the encoded-sample count as above, with no start trim;
- at 48 kHz every input sample is in the output;
- DTS-HD MA: every unit is core + ExSS within the bound, probes as `DTS-HD MA` 2 ch, and the XLL
  decodes bit-exactly to the PCM sent to the core encoder;
- at 48 kHz that PCM is the FLAC's own PCM bit for bit (the mono source on both channels).

5.1 sources (`run_surround`), DTS-HD MA target with `--output-channels 6`, one tone per channel: AAC at 48
and 44.1 kHz (with the reset and seek cases), FLAC 24-bit 5.1(side), 16-bit 5.1 with 32768-sample blocks
and 24-bit 96 kHz 5.1:

- every unit is core + ExSS, at most `DCAXLL_MAX_UNIT_BYTES_24(6, 2012)` = 11951 bytes, with no writer
  errors, and probes as `DTS-HD MA`, 6 channels, 5.1(side);
- the XLL decodes bit-exactly to the PCM sent to the core encoder, and each channel plays its own tone;
- at 48 kHz that PCM is the FLAC's own PCM bit for bit, with side and with back surrounds;
- a source announced as 5.1 that decodes to mono or stereo plays on C, or on L and R, only.

The 5.1 core's LFE has no impulse, so it is judged by its SNR (about 14 dB: the LFE filter takes 2 dB off the
50 Hz tone). It fails with FFmpeg before 9.1, whose dcaenc encodes it wrong (DESIGN.md §11).
