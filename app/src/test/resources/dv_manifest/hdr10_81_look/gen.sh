#!/bin/sh
# Makes the look variant of the HDR10 -> Dolby Vision 8.1 playback manifest fixture (README.md) in
# this directory: the `mkvdovi manifest --look auto` of ../hdr10_81/hdr10_81.mkv and mkvdovi's own
# 8.1 RPUs of the same clip with the same look. The clip and its AUs are hdr10_81's, unchanged.
#
# Needs mkvdovi (with hdr_analyzer_mvp next to it) that writes a manifest's look (hdr-analyze
# cacc0af or later) and dovi_tool; MKVDOVI and DOVI_TOOL name other binaries. --look auto is given
# explicitly, so a build without the analyzer's light levels refuses instead of writing an L3-only
# look; --hwaccel none keeps the decode, and so the L1, the same on every machine.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
clip="$here/../hdr10_81/hdr10_81.mkv"
MKVDOVI=${MKVDOVI:-mkvdovi}
DOVI_TOOL=${DOVI_TOOL:-dovi_tool}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"

cp "$clip" hdr10_81.mkv
"$MKVDOVI" manifest hdr10_81.mkv --work-dir work --look auto --hwaccel none >manifest.log 2>&1 ||
  { cat manifest.log; exit 1; }

mkdir conv
cp hdr10_81.mkv conv/
(cd conv && "$MKVDOVI" hdr10_81.mkv --keep-source --look auto --hwaccel none >../convert.log 2>&1) ||
  { cat convert.log; exit 1; }
ffmpeg -hide_banner -loglevel error -i conv/hdr10_81.DV.mkv -map 0:v:0 -c:v copy -bsf:v hevc_mp4toannexb -f hevc -y dv.hevc
# One record per picture, in presentation order.
"$DOVI_TOOL" extract-rpu dv.hevc -o hdr10_81_look.mkvdovi.RPU.bin >/dev/null

cp hdr10_81_look.mkvdovi.RPU.bin "$here/"
cp work/hdr10_81.dvmanifest.json "$here/hdr10_81_look.dvmanifest.json"
