import unittest

from release import check, notes


class ReleaseTest(unittest.TestCase):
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
        for invalid in ("", "## 0.7.0\n\n", log + log):
            with self.assertRaisesRegex(SystemExit, "CHANGELOG"):
                notes("0.7.0", invalid)


if __name__ == "__main__":
    unittest.main()
