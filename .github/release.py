"""Compare manifests in CI, or verify two APKs and print a tagged release's notes."""

import argparse
import re
import subprocess
import sys
from pathlib import Path
from xml.etree import ElementTree
from zipfile import ZIP_STORED, ZipFile


def check_apks(universal: Path, arm64: Path):
    """Both downloads must contain the same app and the same ARM64 binary."""
    abis = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
    libs = {f"lib/{abi}/libkirakira.so" for abi in abis}
    with ZipFile(universal) as full, ZipFile(arm64) as slim:
        for apk in (full, slim):
            names = apk.namelist()
            if len(names) != len(set(names)):
                sys.exit(f"Duplicate entries in {apk.filename}")
            for required in ("classes.dex", "resources.arsc"):
                if required not in names:
                    sys.exit(f"Missing {required} in {apk.filename}")
            if not apk.getinfo("classes.dex").file_size:
                sys.exit(f"Empty classes.dex in {apk.filename}")
        if {s for s in full.namelist() if s.startswith("lib/")} != libs:
            sys.exit("Unexpected native libraries in the universal APK")
        shared = {s for s in full.namelist() if not s.startswith(("lib/", "META-INF/"))}
        shared.add("lib/arm64-v8a/libkirakira.so")
        if {s for s in slim.namelist() if not s.startswith("META-INF/")} != shared:
            sys.exit("Unexpected files in the ARM64 APK")
        # Android loads these entries directly from the APK. zipalign
        # skips compressed entries, and byte comparisons decompress them.
        for apk in (full, slim):
            for entry in apk.infolist():
                if entry.filename in libs or entry.filename == "resources.arsc":
                    if entry.compress_type != ZIP_STORED or not entry.file_size:
                        sys.exit(f"{entry.filename} must be nonempty and uncompressed in {apk.filename}")
        for name in shared:
            if slim.read(name) != full.read(name):
                sys.exit(f"ARM64 APK differs in {name}")


def version(path: Path) -> tuple[str, int]:
    try:
        if path.suffix.lower() == ".apk":
            badging = subprocess.check_output(["aapt2", "dump", "badging", path], text=True)
            package_line = next((line for line in badging.splitlines() if line.startswith("package:")), "")
            fields = dict(re.findall(r"(\w+)='([^']*)'", package_line))
            package, name, code = fields["name"], fields["versionName"], fields["versionCode"]
        else:
            attrs = ElementTree.parse(path).getroot().attrib
            android = "{http://schemas.android.com/apk/res/android}"
            package = attrs["package"]
            name, code = attrs[android + "versionName"], attrs[android + "versionCode"]
        number = int(code)
    except (KeyError, ValueError, ElementTree.ParseError) as error:
        sys.exit(f"Invalid version metadata in {path}: {error}")
    if number < 1:
        sys.exit(f"Expected a positive versionCode in {path}")
    if package != "town.aly.kirakira":
        sys.exit(f"Unexpected package {package} in {path}")
    part = r"(?:0|[1-9][0-9]*)"
    if not re.fullmatch(rf"{part}\.{part}\.{part}", name):
        sys.exit(f"Expected a MAJOR.MINOR.PATCH version in {path}, got {name!r}")
    return name, number


def check(previous: tuple[str, int], candidate: tuple[str, int], tag: str | None = None):
    name, code = candidate
    old_name, old_code = previous
    if tag is None and candidate == previous:
        return  # Ordinary commits can keep the current version.
    if tag is not None and tag != f"v{name}":
        sys.exit(f"Tag {tag} does not match APK version {name}")
    if tuple(map(int, name.split("."))) <= tuple(map(int, old_name.split("."))):
        sys.exit(f"versionName must increase beyond {old_name}, got {name}")
    if code <= old_code:
        sys.exit(f"versionCode must increase beyond {old_code}, got {code}")


def notes(name: str, changelog: str) -> str:
    entries = []
    for section in re.split(r"^(?=#{1,2} )", changelog, flags=re.MULTILINE):
        title, _, body = section.partition("\n")
        if title.startswith("## ") and title[3:].strip() == name:
            entries.append(body.strip())
    if len(entries) != 1 or not entries[0]:
        sys.exit(f"Expected one nonempty '## {name}' entry in CHANGELOG.md")
    return entries[0]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check-apks", nargs=2, type=Path, metavar=("FULL", "ARM64"))
    parser.add_argument("--changelog", type=Path,
                        default=Path(__file__).resolve().parent.parent / "CHANGELOG.md")
    parser.add_argument("old", nargs="?", type=Path)
    parser.add_argument("new", nargs="?", type=Path)
    parser.add_argument("tag", nargs="?")
    parser.add_argument("arm64", nargs="?", type=Path)
    args = parser.parse_args()
    if args.check_apks:
        if args.old:
            parser.error("--check-apks takes exactly two APKs")
        check_apks(*args.check_apks)
        sys.exit(0)
    if not args.new:
        parser.error("expected OLD and NEW manifests or APKs")
    previous = version(args.old)
    candidate = version(args.new)
    if args.arm64:
        check_apks(args.new, args.arm64)
    check(previous, candidate, args.tag)
    print(notes(candidate[0], args.changelog.read_text(encoding="utf-8")))
