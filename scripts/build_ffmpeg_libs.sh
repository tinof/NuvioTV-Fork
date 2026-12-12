#!/usr/bin/env bash
# Build the static FFmpeg libraries and the header tree that :ffmpeg-decoder-downmix links
# (FFMPEG_SOURCE_DIR and FFMPEG_BUILD_DIR), for the four Android ABIs, on macOS or Linux.
#
#   scripts/build_ffmpeg_libs.sh [<out dir>]     default ~/.local/share/nuvio-ffmpeg/ffmpeg-<version>
#
# Writes <out>/headers and <out>/static-libs/<abi>/lib{avcodec,avutil,swresample}.a and prints the two
# local.properties lines. It refuses to write over an existing <out>. Next: scripts/shield_cloud_setup.py
# ffmpeg packs them for the cloud build.
#
# The source is the release archive, pinned by sha256. On 2026-12-12 its signature was checked against
# the FFmpeg release key FCF986EA15E6E293A5644F10B4322F04D67658D8. To move to another version, check the
# signature of the new archive, then change the two lines below.
set -euo pipefail

VERSION=9.1
SHA256=1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433
NDK_VERSION="${NDK_VERSION:-29.0.14206865}"   # ndkVersion of ffmpeg-decoder-downmix/build.gradle.kts
API=24                                        # its minSdk

DECODERS="aac aac_latm ac3 eac3 dca mlp truehd flac alac vorbis opus mp1 mp2 mp3
  wmav1 wmav2 wmapro wmalossless wmavoice ape wavpack tta shorten tak
  atrac1 atrac3 atrac3p cook nellymoser ra_144 ra_288 sipr
  gsm gsm_ms amrnb amrwb
  pcm_alaw pcm_mulaw pcm_bluray pcm_dvd pcm_f32be pcm_f32le pcm_f64be pcm_f64le
  pcm_s8 pcm_s8_planar pcm_s16be pcm_s16le pcm_s16le_planar pcm_s24be pcm_s24le
  pcm_s24le_planar pcm_s32be pcm_s32le pcm_s32le_planar pcm_s64be pcm_s64le
  pcm_u8 pcm_u16be pcm_u16le pcm_u24be pcm_u24le pcm_u32be pcm_u32le
  adpcm_ima_wav adpcm_ima_qt adpcm_ms adpcm_swf adpcm_yamaha adpcm_g726"
ENCODERS="ac3 dca"

out="${1:-$HOME/.local/share/nuvio-ffmpeg/ffmpeg-$VERSION}"
case "$out" in /*) ;; *) out="$PWD/$out" ;; esac   # the build changes directory
[ ! -e "$out" ] || { echo "$out exists; remove it or name another directory" >&2; exit 1; }
sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
bin="$(echo "$sdk/ndk/$NDK_VERSION/toolchains/llvm/prebuilt"/*/bin)"
[ -x "$bin/llvm-ar" ] || { echo "no NDK $NDK_VERSION under $sdk/ndk" >&2; exit 1; }
jobs="$(getconf _NPROCESSORS_ONLN)"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
curl -fsSL "https://ffmpeg.org/releases/ffmpeg-$VERSION.tar.xz" -o "$work/ffmpeg.tar.xz"
echo "$SHA256  $work/ffmpeg.tar.xz" | shasum -a 256 -c - >/dev/null || { echo "the archive does not match its pinned sha256" >&2; exit 1; }
tar -xf "$work/ffmpeg.tar.xz" -C "$work"
src="$work/ffmpeg-$VERSION"
cd "$src"

flags=(--disable-everything --disable-programs --disable-doc --disable-autodetect --disable-vulkan
  --disable-avdevice --disable-avformat --disable-swscale --disable-avfilter --disable-network
  --disable-symver --enable-swresample --enable-static --disable-shared)
for d in $DECODERS; do flags+=("--enable-decoder=$d"); done
for e in $ENCODERS; do flags+=("--enable-encoder=$e"); done

build_abi() {
  local abi="$1" arch="$2" cc="$3"
  shift 3
  echo "== $abi"
  [ ! -f ffbuild/config.mak ] || make distclean >/dev/null 2>&1
  ./configure "${flags[@]}" --target-os=android --enable-cross-compile --arch="$arch" \
    --cc="$bin/$cc$API-clang" --cxx="$bin/$cc$API-clang++" --ar="$bin/llvm-ar" --nm="$bin/llvm-nm" \
    --ranlib="$bin/llvm-ranlib" --strip="$bin/llvm-strip" "$@" >"$work/configure-$abi.log" 2>&1 \
    || { tail -20 "$work/configure-$abi.log" >&2; exit 1; }
  # configure only warns about a name it does not know, and the codec would be missing at run time.
  for d in $DECODERS; do
    grep -q "^#define CONFIG_$(echo "$d" | tr "[:lower:]" "[:upper:]")_DECODER 1" config_components.h || { echo "$abi: no decoder $d" >&2; exit 1; }
  done
  for e in $ENCODERS; do
    grep -q "^#define CONFIG_$(echo "$e" | tr "[:lower:]" "[:upper:]")_ENCODER 1" config_components.h || { echo "$abi: no encoder $e" >&2; exit 1; }
  done
  make -j"$jobs" >"$work/make-$abi.log" 2>&1 || { tail -20 "$work/make-$abi.log" >&2; exit 1; }
  mkdir -p "$work/out/static-libs/$abi"
  cp libavcodec/libavcodec.a libavutil/libavutil.a libswresample/libswresample.a "$work/out/static-libs/$abi/"
}

build_abi armeabi-v7a arm armv7a-linux-androideabi --cpu=armv7-a --enable-neon
build_abi arm64-v8a aarch64 aarch64-linux-android
build_abi x86 x86 i686-linux-android --disable-asm
build_abi x86_64 x86_64 x86_64-linux-android --disable-asm

# The module only includes public headers, so one tree with a plain configuration serves every ABI.
make distclean >/dev/null 2>&1
./configure --disable-everything --disable-programs --disable-doc --disable-asm --disable-autodetect >/dev/null
sh ffbuild/version.sh . libavutil/ffversion.h
cp -R "$src" "$work/out/headers"

mkdir -p "$(dirname "$out")"
mv "$work/out" "$out"
echo "FFMPEG_SOURCE_DIR=$out/headers"
echo "FFMPEG_BUILD_DIR=$out/static-libs"
