from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile

from release import check, check_apks, notes, version


class ReleaseTest(unittest.TestCase):
    def test_arm64_is_an_exact_subset_of_universal(self):
        with tempfile.TemporaryDirectory() as directory:
            full = Path(directory) / "all.apk"
            slim = Path(directory) / "arm64.apk"
            with ZipFile(full, "w") as apk:
                apk.writestr("classes.dex", b"dex")
                apk.writestr("resources.arsc", b"resources")
                for abi in ["arm64-v8a", "armeabi-v7a", "x86", "x86_64"]:
                    apk.writestr(f"lib/{abi}/libkirakira.so", abi.encode())
            for data in [b"arm64-v8a", b"x86"]:
                with ZipFile(slim, "w") as apk:
                    apk.writestr("classes.dex", b"dex")
                    apk.writestr("resources.arsc", b"resources")
                    apk.writestr("lib/arm64-v8a/libkirakira.so", data)
                if data == b"arm64-v8a":
                    check_apks(full, slim)
                else:
                    with self.assertRaisesRegex(SystemExit, "differs"):
                        check_apks(full, slim)
            with ZipFile(slim, "a") as apk:
                apk.writestr("lib/x86/libkirakira.so", b"x86")
            with self.assertRaisesRegex(SystemExit, "Unexpected files"):
                check_apks(full, slim)

    def test_install_requires_stored_nonempty_native_code_and_resources(self):
        with tempfile.TemporaryDirectory() as directory:
            full, slim = (Path(directory) / name for name in ("all.apk", "arm.apk"))
            for target, member, payload in [
                (full, "lib/x86/libkirakira.so", b"code"),
                (slim, "lib/arm64-v8a/libkirakira.so", b"code"),
                (full, "resources.arsc", b"res"),
                (slim, "resources.arsc", b""),
            ]:
                with self.subTest(apk=target, entry=member):
                    for path in (full, slim):
                        abis = ["arm64-v8a"]
                        if path == full:
                            abis.extend(["armeabi-v7a", "x86", "x86_64"])
                        entries = {f"lib/{abi}/libkirakira.so": b"code" for abi in abis}
                        entries["classes.dex"] = b"dex"
                        entries["resources.arsc"] = b"res"
                        with ZipFile(path, "w") as apk:
                            for name, data in entries.items():
                                bad = path == target and name == member
                                apk.writestr(name, payload if bad else data,
                                             ZIP_DEFLATED if bad and payload else ZIP_STORED)
                    with self.assertRaisesRegex(SystemExit, "uncompressed"):
                        check_apks(full, slim)

    def test_dex_required_and_duplicates_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            full, slim = (Path(directory) / name for name in ("all.apk", "arm.apk"))
            for path in (full, slim):
                with ZipFile(path, "w") as apk:
                    apk.writestr("resources.arsc", b"resources")
            with self.assertRaisesRegex(SystemExit, "Missing classes.dex"):
                check_apks(full, slim)
            with ZipFile(full, "a") as apk:
                apk.writestr("classes.dex", b"")
            with self.assertRaisesRegex(SystemExit, "Empty classes.dex"):
                check_apks(full, slim)
            with ZipFile(full, "a") as apk, self.assertWarns(UserWarning):
                apk.writestr("classes.dex", b"dex")
            with self.assertRaisesRegex(SystemExit, "Duplicate"):
                check_apks(full, slim)

    def test_cli(self):
        script = Path(__file__).resolve().with_name("release.py")
        manifest = script.parent.parent / "AndroidManifest.xml"
        command = [sys.executable, "-B", script]
        for args in ([], ["one"], ["one", "two", "three"]):
            result = subprocess.run([*command, "--check-apks", *args], capture_output=True)
            self.assertEqual(result.returncode, 2)
        args = [*command, manifest, manifest]
        output = subprocess.check_output(args, cwd="/tmp", text=True)
        self.assertTrue(output.strip())
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "log.md"
            log.write_text(f"## {version(manifest)[0]}\nCustom")
            self.assertEqual(subprocess.check_output([*args, "--changelog", log], text=True), "Custom\n")

    def test_invalid_xml_and_nonpositive_code(self):
        with tempfile.TemporaryDirectory() as tmp:
            for code in ("0", "-1"):
                path = self._write_manifest(
                    tmp, f'package="town.aly.kirakira" android:versionCode="{code}" android:versionName="1.0.0"'
                )
                with self.assertRaisesRegex(SystemExit, "positive versionCode"):
                    version(path)
            path.write_text("<manifest")
            with self.assertRaisesRegex(SystemExit, "Invalid version"):
                version(path)

    def _write_manifest(self, directory: str, attrs: str) -> Path:
        manifest = Path(directory) / "AndroidManifest.xml"
        manifest.write_text(
            f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" {attrs}/>\n',
            encoding="utf-8",
        )
        return manifest

    def test_ordinary_builds_can_keep_the_version(self):
        check(("0.6.0", 12), ("0.6.0", 12))
        with self.assertRaisesRegex(SystemExit, "versionName"):
            check(("0.6.0", 12), ("0.6.0", 12), "v0.6.0")

    def test_both_versions_must_advance(self):
        check(("0.9.0", 15), ("0.10.0", 16), "v0.10.0")
        for code in (14, 15):
            with self.assertRaisesRegex(SystemExit, "versionCode"):
                check(("0.9.0", 15), ("0.10.0", code))
        with self.assertRaisesRegex(SystemExit, "versionName"):
            check(("0.9.0", 15), ("0.8.9", 16))
        with self.assertRaisesRegex(SystemExit, "Tag"):
            check(("0.9.0", 15), ("0.10.0", 16), "v0.10.1")

    def test_notes_only_include_the_requested_release(self):
        log = "# Updates\n\n## 0.7.0\n\nBloom\n\n## 0.6.0\n\nFirst release\n"
        self.assertEqual(notes("0.7.0", log), "Bloom")
        self.assertEqual(notes("0.7.0", "## 0.7.0\nBloom\n# Archive\nOld"), "Bloom")
        for invalid in ("", "## 0.7.0\n\n", log + log):
            with self.assertRaisesRegex(SystemExit, "CHANGELOG"):
                notes("0.7.0", invalid)

    def test_version_parses_valid_manifest(self):
        with tempfile.TemporaryDirectory() as tmp:
            manifest = self._write_manifest(
                tmp,
                'package="town.aly.kirakira" android:versionCode="16" android:versionName="0.7.3"',
            )
            self.assertEqual(version(manifest), ("0.7.3", 16))

            zero_manifest = self._write_manifest(
                tmp,
                'package="town.aly.kirakira" android:versionCode="1" android:versionName="0.0.0"',
            )
            self.assertEqual(version(zero_manifest), ("0.0.0", 1))

    def test_version_rejects_invalid_manifest(self):
        with tempfile.TemporaryDirectory() as tmp:
            wrong_pkg = self._write_manifest(
                tmp,
                'package="com.example.other" android:versionCode="16" android:versionName="0.7.3"',
            )
            with self.assertRaisesRegex(SystemExit, "Unexpected package"):
                version(wrong_pkg)

            for bad_name in ("v0.7.3", "01.2.3", "0.7", "0.7.3-rc1", ""):
                bad_semver = self._write_manifest(
                    tmp,
                    f'package="town.aly.kirakira" android:versionCode="16" android:versionName="{bad_name}"',
                )
                with self.assertRaisesRegex(SystemExit, "MAJOR.MINOR.PATCH"):
                    version(bad_semver)

            for missing_attrs in (
                'package="town.aly.kirakira" android:versionName="0.7.3"',
                'package="town.aly.kirakira" android:versionCode="16"',
                'android:versionCode="16" android:versionName="0.7.3"',
            ):
                missing = self._write_manifest(tmp, missing_attrs)
                with self.assertRaisesRegex(SystemExit, "Invalid version"):
                    version(missing)

            for bad_code in ("abc", "1.5", ""):
                non_int = self._write_manifest(
                    tmp,
                    f'package="town.aly.kirakira" android:versionCode="{bad_code}" android:versionName="0.7.3"',
                )
                with self.assertRaisesRegex(SystemExit, "Invalid version"):
                    version(non_int)

    def test_version_parses_valid_apk_badging(self):
        badging = (
            "warning: ignoring unknown resource\n"
            "package: name='town.aly.kirakira' versionCode='16' versionName='0.7.3' "
            "platformBuildVersionName='15' platformBuildVersionCode='35'\n"
            "sdkVersion:'33'\n"
            "targetSdkVersion:'35'\n"
        )
        apk = Path("kirakira.APK")
        with patch("release.subprocess.check_output", return_value=badging) as mock_run:
            self.assertEqual(version(apk), ("0.7.3", 16))
        mock_run.assert_called_once_with(["aapt2", "dump", "badging", apk], text=True)

    def test_version_rejects_invalid_apk_badging(self):
        apk = Path("kirakira.apk")

        wrong_pkg = "package: name='com.example.other' versionCode='16' versionName='0.7.3'\n"
        with patch("release.subprocess.check_output", return_value=wrong_pkg):
            with self.assertRaisesRegex(SystemExit, "Unexpected package"):
                version(apk)

        bad_semver = "package: name='town.aly.kirakira' versionCode='16' versionName='v0.7.3'\n"
        with patch("release.subprocess.check_output", return_value=bad_semver):
            with self.assertRaisesRegex(SystemExit, "MAJOR.MINOR.PATCH"):
                version(apk)

        for missing_field in (
            "warning only",
            "package: name='town.aly.kirakira' versionCode='16'\n",
            "package: name='town.aly.kirakira' versionName='0.7.3'\n",
            "package: versionCode='16' versionName='0.7.3'\n",
        ):
            with patch("release.subprocess.check_output", return_value=missing_field):
                with self.assertRaisesRegex(SystemExit, "Invalid version"):
                    version(apk)

        non_int_code = "package: name='town.aly.kirakira' versionCode='not-an-int' versionName='0.7.3'\n"
        with patch("release.subprocess.check_output", return_value=non_int_code):
            with self.assertRaisesRegex(SystemExit, "Invalid version"):
                version(apk)

        err = subprocess.CalledProcessError(1, ["aapt2", "dump", "badging", apk])
        with patch("release.subprocess.check_output", side_effect=err):
            with self.assertRaises(subprocess.CalledProcessError):
                version(apk)


if __name__ == "__main__":
    unittest.main()
