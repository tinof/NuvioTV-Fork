#!/usr/bin/env bash
# libnuvio_rpu.so is built first by scripts/build_rpu_builder.sh when cargo-ndk is installed.
#
#
# - --suffix      applicationId suffix (default .shield, the same package CI builds).
# - --benchmark   build :app:assembleFullBenchmark (release-like, for UI timings) instead of debug.
# - --install     install on $ANDROID_SERIAL (required) and compare the on-device sha256.
#
# else AGP's ~/.android/debug.keystore. The .shield package on the Shield is signed with the CI
# key; installing a build with another key over it fails, so this script refuses that up front.
# It never uninstalls and never clears app data.
#
# Version: upstream's app/build.gradle.kts falls back to versionCode 1568 / "1.1.0-nt.9.2" without
# -ParcVersionCode / -ParcVersionName, below the 1579 / "1.1.0-nt.10" fork builds already installed,
# so `install -r` would be refused as a downgrade. The script passes 1580 / "1.1.0-nt.10.shield"
# (VersionUtils ranks that name above nt.10 and below a later nt.11 release);
# NUVIO_VERSION_CODE and NUVIO_VERSION_NAME override them (keep the code above the installed one).
#
# Every build runs sync.py protected-apk on the APK and stops when it fails. It also checks where the
set -euo pipefail

suffix=".shield"
variant="Debug"
debuggable=false
install=false
allow_empty_config=false
while [ $# -gt 0 ]; do
  case "$1" in
    --suffix) suffix="$2"; shift 2 ;;
    --benchmark) variant="Benchmark"; shift ;;
    --debuggable) debuggable=true; shift ;;
    --install) install=true; shift ;;
    --allow-empty-config) allow_empty_config=true; shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"

export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
version_code="${NUVIO_VERSION_CODE:-1580}"
version_name="${NUVIO_VERSION_NAME:-1.1.0-nt.10.shield}"
case "$version_code" in
  ''|*[!0-9]*) echo "NUVIO_VERSION_CODE must be a whole number, was '$version_code'" >&2; exit 2 ;;
esac
  # libnuvio_rpu.so (Dolby Vision conversion, arm64-v8a only) is built by cargo-ndk, not Gradle.
  rpu_lib="app/src/main/jniLibs/arm64-v8a/libnuvio_rpu.so"
  if cargo ndk --version >/dev/null 2>&1; then
    scripts/build_rpu_builder.sh
  elif [ -f "$rpu_lib" ]; then
    echo "warning: cargo-ndk not found; packaging the existing $rpu_lib without rebuilding it" \
      "(sha256 $(shasum -a 256 "$rpu_lib" | cut -d' ' -f1), modified $(date -r "$rpu_lib" '+%Y-%m-%d %H:%M:%S'))" >&2
  else
    echo "warning: cargo-ndk not found; the APK has no libnuvio_rpu.so, so Dolby Vision conversion is off" >&2
    exit 1
  fi

# Before the build log and the install: an APK without the protected features is not a build.
code=0
if [ "$code" -eq 4 ] && [ "${NUVIO_ALLOW_NATIVE_MISMATCH:-}" = "1" ]; then
  echo "warning: the native origin check failed; keeping this build because NUVIO_ALLOW_NATIVE_MISMATCH=1" >&2
elif [ "$code" -eq 4 ]; then
  echo "the native origin check failed on $apk; fix the FAIL lines above, or keep this build with NUVIO_ALLOW_NATIVE_MISMATCH=1" >&2
  exit 1
elif [ "$code" -ne 0 ]; then
  echo "protected-apk failed on $apk with exit $code; no override keeps this build" >&2
  exit 1
fi

tools="$(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
pkg="$("$tools/aapt2" dump badging "$apk" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")"
cert="$("$tools/apksigner" verify --print-certs "$apk" | sed -n 's/.*SHA-256 digest: //p' | head -1)"
local_sha="$(shasum -a 256 "$apk" | cut -d' ' -f1)"
echo "== $apk"
echo "   package $pkg"
echo "   cert    $cert"
echo "   sha256  $local_sha"
# Outside build/, so `./gradlew clean` keeps it; /ship:roadmap-next's new-build probe reads it.
mkdir -p .local

$install || exit 0

serial="${ANDROID_SERIAL:?set ANDROID_SERIAL to the Shield (host:5555) to install}"
# A ~120 MB APK over Wi-Fi needs longer than a shell call.
device="$(adb shell getprop ro.product.device | tr -d '\r')"
[ "$device" = "mdarcy" ] || { echo "device is '$device', not mdarcy; not installing" >&2; exit 1; }

# A key mismatch would fail the install anyway; check first so the error is clear.
# pm path exits 1 when the package is not installed.
installed_path="$( (adb shell pm path "$pkg" 2>/dev/null || true) | head -1 | sed 's/^package://' | tr -d '\r')"
if [ -n "$installed_path" ]; then
  tmp="$(mktemp -d)"
  adb_long pull "$installed_path" "$tmp/installed.apk" >/dev/null
  installed_cert="$("$tools/apksigner" verify --print-certs "$tmp/installed.apk" | sed -n 's/.*SHA-256 digest: //p' | head -1)"
  rm -rf "$tmp"
  if [ "$installed_cert" != "$cert" ]; then
    echo "installed $pkg is signed with $installed_cert, this build with $cert; not installing (no uninstall)" >&2
    exit 1
  fi
fi

echo "== installing $pkg on $device"
adb_long install -r "$apk"
device_path="$(adb shell pm path "$pkg" | head -1 | sed 's/^package://' | tr -d '\r')"
device_sha="$(adb shell sha256sum "$device_path" | cut -d' ' -f1 | tr -d '\r')"
if [ "$device_sha" = "$local_sha" ]; then
  echo "== installed hash matches: $device_sha"
else
  echo "installed hash $device_sha does not match $local_sha" >&2
  exit 1
fi
