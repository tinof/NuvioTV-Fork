"""scripts/build_ffmpeg_libs.sh with a stand-in FFmpeg archive, NDK, curl and shasum."""

import os
import subprocess
import tarfile
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "build_ffmpeg_libs.sh"
ABIS = ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")

# Writes the config the real configure writes: one line per --enable-decoder and --enable-encoder.
CONFIGURE = r"""#!/bin/sh
: > config_components.h
for a in "$@"; do
  case "$a" in
    --enable-decoder=*|--enable-encoder=*)
      kind=${a#--enable-}; name=${kind#*=}; kind=${kind%%=*}
      [ "$name" = "$SKIP_CODEC" ] && continue
      echo "#define CONFIG_$(echo "${name}_$kind" | tr a-z A-Z) 1" >> config_components.h ;;
  esac
done
touch ffbuild/config.mak
"""
MAKEFILE = """all:
\tmkdir -p libavcodec libavutil libswresample
\ttouch libavcodec/libavcodec.a libavutil/libavutil.a libswresample/libswresample.a
distclean:
\trm -f ffbuild/config.mak
"""


class BuildFfmpegLibs(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        version = next(l.split("=")[1] for l in SCRIPT.read_text().splitlines() if l.startswith("VERSION="))
        src = self.root / f"ffmpeg-{version}"
        self.write(src / "configure", CONFIGURE, 0o755)
        self.write(src / "Makefile", MAKEFILE)
        self.write(src / "ffbuild/version.sh", 'mkdir -p "$1/libavutil"; echo v > "$1/$2"\n')
        with tarfile.open(self.root / "ffmpeg.tar", "w") as tar:
            tar.add(src, src.name)
        # curl ... -o <file>: the last argument is the target.
        self.write(self.root / "bin/curl", f'#!/bin/sh\nfor t; do :; done\ncp "{self.root}/ffmpeg.tar" "$t"\n', 0o755)
        self.write(self.root / "bin/shasum", '#!/bin/sh\ncat >/dev/null\nexit "${SHASUM_EXIT:-0}"\n', 0o755)
        self.write(self.root / "sdk/ndk/test/toolchains/llvm/prebuilt/host/bin/llvm-ar", "#!/bin/sh\n", 0o755)
        self.cwd = self.root / "caller"
        self.cwd.mkdir()

    def write(self, path, text, mode=0o644):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        path.chmod(mode)

    def run_script(self, *args, **env):
        return subprocess.run(
            ["bash", str(SCRIPT), *args], cwd=self.cwd, capture_output=True, text=True,
            env={**os.environ, "PATH": f"{self.root}/bin:{os.environ['PATH']}", "ANDROID_HOME": f"{self.root}/sdk",
                 "NDK_VERSION": "test", "HOME": str(self.root), "SKIP_CODEC": "", **env})

    def assert_built(self, out, result):
        self.assertEqual(0, result.returncode, result.stderr)
        for abi in ABIS:
            self.assertTrue((out / "static-libs" / abi / "libavcodec.a").is_file(), abi)
        self.assertTrue((out / "headers/libavutil/ffversion.h").is_file())
        self.assertIn(f"FFMPEG_SOURCE_DIR={out}/headers\nFFMPEG_BUILD_DIR={out}/static-libs\n", result.stdout)

    def test_relative_out_dir_is_the_callers(self):
        self.assert_built(self.cwd / "build/ffmpeg", self.run_script("build/ffmpeg"))

    def test_absolute_out_dir(self):
        self.assert_built(self.root / "libs", self.run_script(str(self.root / "libs")))

    def test_existing_out_dir_is_refused(self):
        (self.cwd / "libs").mkdir()
        result = self.run_script("libs")
        self.assertEqual(1, result.returncode)
        self.assertIn("exists", result.stderr)

    def test_a_codec_configure_does_not_know_stops_the_build(self):
        result = self.run_script("libs", SKIP_CODEC="truehd")
        self.assertEqual(1, result.returncode)
        self.assertIn("no decoder truehd", result.stderr)
        self.assertFalse((self.cwd / "libs").exists())

    def test_a_wrong_archive_stops_the_build(self):
        result = self.run_script("libs", SHASUM_EXIT="1")
        self.assertEqual(1, result.returncode)
        self.assertIn("pinned sha256", result.stderr)


if __name__ == "__main__":
    unittest.main()
