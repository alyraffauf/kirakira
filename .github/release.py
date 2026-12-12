"""Compare manifests in CI, or verify two APKs and print a tagged release's notes."""

import re
import subprocess
import sys
from pathlib import Path
from xml.etree import ElementTree


def version(path: Path) -> tuple[str, int]:
    if path.suffix == ".apk":
        badging = subprocess.check_output(["aapt2", "dump", "badging", path], text=True)
        fields = dict(re.findall(r"(\w+)='([^']*)'", badging.splitlines()[0]))
        package, name, code = fields["name"], fields["versionName"], fields["versionCode"]
    else:
        attrs = ElementTree.parse(path).getroot().attrib
        android = "{http://schemas.android.com/apk/res/android}"
        package = attrs["package"]
        name, code = attrs[android + "versionName"], attrs[android + "versionCode"]

    if package != "town.aly.kirakira":
        sys.exit(f"Unexpected package {package} in {path}")
    part = r"(?:0|[1-9][0-9]*)"
    if not re.fullmatch(rf"{part}\.{part}\.{part}", name):
        sys.exit(f"Expected a MAJOR.MINOR.PATCH version in {path}, got {name!r}")
    return name, int(code)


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
    for section in re.split(r"^## ", changelog, flags=re.MULTILINE)[1:]:
        title, _, body = section.partition("\n")
        if title.strip() == name:
            entries.append(body.strip())
    if len(entries) != 1 or not entries[0]:
        sys.exit(f"Expected one nonempty '## {name}' entry in CHANGELOG.md")
    return entries[0]


if __name__ == "__main__":
    if len(sys.argv) not in (3, 4):
        sys.exit("Usage: release.py OLD.xml NEW.xml | OLD.apk NEW.apk TAG")
    previous = version(Path(sys.argv[1]))
    candidate = version(Path(sys.argv[2]))
    tag = sys.argv[3] if len(sys.argv) == 4 else None
    check(previous, candidate, tag)
    print(notes(candidate[0], Path("CHANGELOG.md").read_text(encoding="utf-8")))
