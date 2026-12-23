import contextlib
import importlib.util
import io
import struct
import tempfile
import unittest
import zipfile
from pathlib import Path

spec = importlib.util.spec_from_file_location("verify_native_apk", Path(__file__).parents[1] / "verify_native_apk.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)

class NativeApkTest(unittest.TestCase):
    def archive(self, root, abi="arm64-v8a", machine=183, elf_class=2, skip=None, real=True, real_rpu=True):
        path = Path(root) / "test.apk"
        header = bytearray(64)
        header[:4] = b"\x7fELF"
        header[4:6] = bytes((elf_class, 1))
        struct.pack_into("<H", header, 18, machine)
        with zipfile.ZipFile(path, "w") as archive:
            for name in module.REQUIRED_BY_ABI[abi]:
                if name == skip:
                    continue
                if name == module.RPU_BUILDER:
                    # real_rpu: True for every marker, False for none, or the bytes to write.
                    if isinstance(real_rpu, bytes):
                        markers = real_rpu
                    else:
                        markers = b" ".join(module.RPU_BUILDER_MARKERS) if real_rpu else b"stub"
                    payload = header + markers
                else:
                    payload = header + (b"dovi-bridge-libdovi-capi-0.2 dovi_convert_rpu_with_mode" if real else b"stub")
                archive.writestr(f"lib/{abi}/{name}", payload)
        return path

    def test_complete_native_feature_set(self):
        with tempfile.TemporaryDirectory() as root:
            result = module.verify(self.archive(root), "arm64-v8a")
            self.assertEqual(4, len(result["nativeLibraries"]))
            self.assertNotIn("lib/arm64-v8a/libass.so", result["nativeLibraries"])
            self.assertIn("lib/arm64-v8a/libnuvio_rpu.so", result["nativeLibraries"])

    def test_armeabi_v7a_does_not_need_the_rpu_builder(self):
        with tempfile.TemporaryDirectory() as root:
            apk = self.archive(root, abi="armeabi-v7a", machine=40, elf_class=1)
            result = module.verify(apk, "armeabi-v7a")
            self.assertEqual(3, len(result["nativeLibraries"]))

    def test_missing_bridge_and_stub_are_rejected(self):
        with tempfile.TemporaryDirectory() as root:
            with self.assertRaisesRegex(ValueError, "Missing native"):
                module.verify(self.archive(root, skip="libdovi_bridge.so"), "arm64-v8a")
            with self.assertRaisesRegex(ValueError, "libasskt.so"):
                module.verify(self.archive(root, skip="libasskt.so"), "arm64-v8a")
            with self.assertRaisesRegex(ValueError, "real libdovi"):
                module.verify(self.archive(root, real=False), "arm64-v8a")

    def test_missing_and_stub_rpu_builder_are_rejected_on_arm64(self):
        with tempfile.TemporaryDirectory() as root:
            with self.assertRaisesRegex(ValueError, "libnuvio_rpu.so"):
                module.verify(self.archive(root, skip=module.RPU_BUILDER), "arm64-v8a")
            with self.assertRaisesRegex(ValueError, "RPU builder"):
                module.verify(self.archive(root, real_rpu=False), "arm64-v8a")
            # Each marker on its own is not enough.
            for marker in module.RPU_BUILDER_MARKERS:
                with self.assertRaisesRegex(ValueError, "RPU builder"):
                    module.verify(self.archive(root, real_rpu=marker), "arm64-v8a")

    def test_an_rpu_builder_without_the_manifest_look_export_is_rejected(self):
        # A library from before DV4.14: nativeRenderShot and the version, no nativeRenderManifestShot.
        old = b"Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeRenderShot nuvio_rpu 0.1.0 dovi_rpu_builder eb727a0"
        self.assertIn(b"Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeRenderManifestShot", module.RPU_BUILDER_MARKERS)
        with tempfile.TemporaryDirectory() as root:
            with self.assertRaisesRegex(ValueError, "RPU builder"):
                module.verify(self.archive(root, real_rpu=old), "arm64-v8a")

    def test_an_rpu_builder_without_the_cm_v40_look_export_is_rejected(self):
        # A library from before DV8.5: the render exports and the version, no nativeUpgradeCmV40Look.
        old = (b"Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeRenderShot "
               b"Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeRenderManifestShot "
               b"Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeUpgradeCmV40 nuvio_rpu 0.1.0 dovi_rpu_builder cacc0af")
        self.assertIn(b"Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeUpgradeCmV40Look", module.RPU_BUILDER_MARKERS)
        with tempfile.TemporaryDirectory() as root:
            with self.assertRaisesRegex(ValueError, "RPU builder"):
                module.verify(self.archive(root, real_rpu=old), "arm64-v8a")
            # The same library with this export and the later one passes.
            whole = (old + b" Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeUpgradeCmV40Look"
                     b" Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeLiveManifestAppend")
            module.verify(self.archive(root, real_rpu=whole), "arm64-v8a")

    def test_an_rpu_builder_without_the_live_manifest_export_is_rejected(self):
        # A library from before DV4.20: every other marker, no nativeLiveManifestAppend.
        live = b"Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeLiveManifestAppend"
        self.assertIn(live, module.RPU_BUILDER_MARKERS)
        old = b" ".join(marker for marker in module.RPU_BUILDER_MARKERS if marker != live) + b"0.1.0 dovi_rpu_builder cacc0af"
        with tempfile.TemporaryDirectory() as root:
            with self.assertRaisesRegex(ValueError, "RPU builder"):
                module.verify(self.archive(root, real_rpu=old), "arm64-v8a")
            module.verify(self.archive(root, real_rpu=old + b" " + live), "arm64-v8a")

    def test_allow_missing_rpu_builder_accepts_an_apk_without_it(self):
        with tempfile.TemporaryDirectory() as root:
            apk = self.archive(root, skip=module.RPU_BUILDER)
            stderr = io.StringIO()
            with contextlib.redirect_stderr(stderr):
                result = module.verify(apk, "arm64-v8a", allow_missing_rpu_builder=True)
            self.assertEqual(3, len(result["nativeLibraries"]))
            self.assertIn("notice: no libnuvio_rpu.so", stderr.getvalue())
            # The other libraries stay required.
            with self.assertRaisesRegex(ValueError, "Missing native"):
                module.verify(self.archive(root, skip="libdovi_bridge.so"), "arm64-v8a", allow_missing_rpu_builder=True)

    def test_allow_missing_rpu_builder_still_checks_a_present_one(self):
        with tempfile.TemporaryDirectory() as root:
            stderr = io.StringIO()
            with contextlib.redirect_stderr(stderr):
                result = module.verify(self.archive(root), "arm64-v8a", allow_missing_rpu_builder=True)
                self.assertIn("lib/arm64-v8a/libnuvio_rpu.so", result["nativeLibraries"])
                with self.assertRaisesRegex(ValueError, "RPU builder"):
                    module.verify(self.archive(root, real_rpu=False), "arm64-v8a", allow_missing_rpu_builder=True)
            self.assertEqual("", stderr.getvalue())

    def test_wrong_machine_and_wrong_abi_are_rejected(self):
        with tempfile.TemporaryDirectory() as root:
            with self.assertRaisesRegex(ValueError, "architecture"):
                module.verify(self.archive(root, machine=40), "arm64-v8a")
            with self.assertRaisesRegex(ValueError, "Missing native"):
                module.verify(self.archive(root, abi="armeabi-v7a"), "arm64-v8a")

if __name__ == "__main__":
    unittest.main()
