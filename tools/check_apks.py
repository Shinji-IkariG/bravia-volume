"""Check the release APK's manifest, version, distribution files and privacy boundaries."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile

sys.dont_write_bytecode = True
from check_public_tree import COMPONENTS, PACKAGE, PERMISSIONS, ROOT, TESTS

UNSIGNED = ROOT / "app/build/outputs/apk/release/app-release-unsigned.apk"
RELEASE = "bravia-volume.apk"


def check(condition, message):
    if not condition:
        raise SystemExit(message)


def tools_dir():
    return Path(os.environ["ANDROID_HOME"]) / "build-tools" / "34.0.0"


def checksum(apk):
    return hashlib.sha256(apk.read_bytes()).hexdigest() + "  " + apk.name + "\n"


def inspect(apk, signed):
    def run(*argv):
        return subprocess.check_output(argv, text=True)

    tools = tools_dir()
    badge = run(tools / "aapt2", "dump", "badging", apk)
    xml = run(tools / "aapt2", "dump", "xmltree", apk, "--file", "AndroidManifest.xml")
    config = (ROOT / "build.gradle").read_text()
    code = re.search(r"ext.releaseCode = (\d+)", config)[1]
    version = re.search(r"ext.releaseName = '([^']+)'", config)[1]
    check(f"name='{PACKAGE}' versionCode='{code}' versionName='{version}'" in badge, "Wrong release identity")
    permissions = re.findall(r"uses-permission[^:]*: name='([^']+)'", badge)
    check(set(permissions) == PERMISSIONS and len(permissions) == len(PERMISSIONS), "Unexpected permissions")
    check("application-debuggable" not in badge and re.search(r":allowBackup\(.*?\)=false", xml),
          "Unexpected debugging or backup settings")
    kinds = re.findall(r"^\s*E: (activity-alias|activity|provider|receiver|service|instrumentation)\b", xml, re.M)
    check(sorted(kinds) == sorted(COMPONENTS), "Unexpected application components")
    check(all(PACKAGE + name in xml for name, _ in COMPONENTS.values()), "Unexpected component names")
    check(len(re.findall(r":exported\(.*?\)=true", xml)) == 1 and
          f"leanback-launchable-activity: name='{PACKAGE}.MainActivity'" in badge,
          "Unexpected exported components or missing TV launcher")
    check(all("android.intent.action." + action in xml
              for action in ("BOOT_COMPLETED", "LOCKED_BOOT_COMPLETED", "MY_PACKAGE_REPLACED")),
          "Missing startup handling")
    with zipfile.ZipFile(apk) as archive:
        check(archive.testzip() is None, "Corrupt APK")
        check(len(set(archive.namelist())) == len(archive.namelist()), "Duplicate APK entries")
        check(archive.read("assets/LICENSE") == (ROOT / "LICENSE").read_bytes(), "License mismatch")
        for name in archive.namelist():
            check(name in {"AndroidManifest.xml", "classes.dex", "resources.arsc", "assets/LICENSE"} or
                  name.startswith(("res/", "META-INF/")), "Unexpected packaged file")
            data = archive.read(name)
            for marker in (*TESTS, "VolumePreflight", "VolumeTest", "lastSuccessfulWrite=", "lastApplyElapsedMs=", "SonyBtVolume", "SonyPcmSync",
                           "PcmWriteQueueTest", "/" + "Users/", "/" + "home/", "BEGIN PRIVATE KEY"):
                check(marker.encode() not in data and marker.encode("utf-16-le") not in data,
                      "Release contains local diagnostics, tests or private metadata")
    if signed:
        run(tools / "apksigner", "verify", apk)
    print(f"PASS {PACKAGE} {version} ({code})")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--signed-dir", type=Path)
    args = parser.parse_args()
    if args.signed_dir:
        apk = args.signed_dir / RELEASE
        check((args.signed_dir / "SHA256SUMS").read_bytes() == checksum(apk).encode("ascii"),
              "Release checksum mismatch")
        inspect(apk, True)
    else:
        inspect(UNSIGNED, False)
