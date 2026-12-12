# DTS-HD MA test fixture

`transcode_4units.dts` (16804 bytes) is the first four access units the AAC-to-DTS-HD MA transcode
wrote in the host test of `ffmpeg-decoder-downmix` (`src/test/native`, case `hd_48000_2ch`: a 48 kHz
stereo AAC tone, the JNI as of commit fc8097a5e with dtshdma 991777a). Each unit is a 2012-byte DTS core
followed by an ExSS (short header form) with the XLL: 4188, 4216, 4200 and 4200 bytes. FFmpeg decodes
it as DTS-HD MA, 2 channels.

`transcode_51_2units.dts` (16852 bytes) is the first two access units of the same test's 5.1 case
`hd51_aac_48000` (a 48 kHz 5.1 AAC with one tone per channel, dcaxll f3cc38a): 8384 and 8468 bytes,
more than the 8172-byte payload of a 2-channel DTS-HD burst. FFmpeg decodes it as DTS-HD MA, 5.1(side).
