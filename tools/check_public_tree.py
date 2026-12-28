#!/usr/bin/env python3
"""Fail closed on unexpected public files or recognizable sensitive content."""
import argparse
import ipaddress
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
ANDROID = "{http://schemas.android.com/apk/res/android}"
PACKAGE = "org.braviavolume"
PERMISSIONS = {
    "android.permission.BLUETOOTH",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.MODIFY_AUDIO_SETTINGS",
    "android.permission.RECEIVE_BOOT_COMPLETED",
    "android.permission.WRITE_SECURE_SETTINGS",
    "com.sony.dtv.settingsprovider.permission.READ_SETTINGS",
}
COMPONENTS = {
    "activity": (".MainActivity", "true"),
    "service": (".VolumeService", "false"),
    "receiver": (".BootReceiver", "false"),
}
WRAPPER = "gradle/wrapper/gradle-wrapper.jar"
WRAPPER_SHA = "d3b261c2820e9e3d8d639ed084900f11f4a86050a8f83342ade7b6bc9b0d2bdd"
# Pin exact device captures after visual and metadata review. Only the
# current files can be staged. Keep retired checksums for history audits.
SCREENSHOTS = {
    "docs/dashboard.png": "8f0a4a5bdff696854e0b0d39e4597e824bea62fed9bd4b868054e62f1648770f",
    "docs/dashboard.zh-CN.png": "a1f12dfa683e5d9c716a8184efc9d5ee3d4dd1ed10b3abc40dd66163df955c04",
}
RETIRED_SCREENSHOTS = {}
ALLOWED = {
    *SCREENSHOTS,
    ".gitignore", ".gitattributes", "README.md", "README.zh-CN.md",
    "docs/testing.md", "docs/testing.zh-CN.md", "tools/check_public_tree.py",
    "tools/test_public_tree.py", "tools/check_apks.py", "tools/sign_release.py",
    ".githooks/pre-commit", ".githooks/commit-msg", ".githooks/pre-push",
    ".github/workflows/check.yml", "build.gradle", "settings.gradle", "gradle.properties",
    "gradlew", "gradlew.bat", WRAPPER, "gradle/wrapper/gradle-wrapper.properties",
    "LICENSE", "gradle/LICENSE", "gradle/NOTICE",
    "app/build.gradle", "app/src/main/AndroidManifest.xml",
}
LOCAL_DIRS = {".gradle", ".idea", "app/build", "build"}
CLASSES = (
    "MainActivity", "VolumeService", "BootReceiver", "Options", "BluetoothController",
    "AudioContract", "AudioControl", "PcmBackend", "PcmController", "PcmWriter", "VolumePolicy",
    "AudioRoute", "Dashboard", "Art",
)
TESTS = ("AudioContractTest", "BluetoothControllerTest", "VolumePolicyTest", "PcmWriterTest")
for source, classes in (("main", CLASSES), ("test", TESTS)):
    ALLOWED.update(f"app/src/{source}/java/{PACKAGE.replace('.', '/')}/{name}.java" for name in classes)
ALLOWED.update(f"app/src/main/res/{q}/strings.xml"
               for q in ("values", "values-b+zh+Hans", "values-b+zh+Hant"))
ALLOWED.update(f"app/src/main/res/drawable/{image}.xml" for image in ("app_icon", "tv_banner"))
ALLOWED_DIRS = {parent.as_posix() for name in ALLOWED for parent in Path(name).parents
                if parent != Path(".")}

PATTERNS = {
    "email address": re.compile(r"[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}"),
    "device hardware address": re.compile(r"(?i)\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\b"),
    "personal home path": re.compile(r"/(?:Users|home)/[^\s/]+|[A-Za-z]:\\Users\\[^\s\\]+"),
    "session identifier": re.compile(r"(?i)\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\b|codex:\/\/threads/"),
    "private key material": re.compile(r"-----BEGIN (?:[A-Z ]*PRIVATE KEY|OPENSSH PRIVATE KEY)-----"),
    "access token": re.compile(r"\b(?:gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,})\b"),
    "literal signing password": re.compile(r"(?i)(?:storepass|keypass|password)\s*[,=:]\s*['\"][^'\"\n]+['\"]"),
}
IPV4 = re.compile(r"(?<![\w.])(?:\d{1,3}\.){3}\d{1,3}(?![\w.])")
IPV6 = re.compile(r"(?i)(?<![\w:])(?:[0-9a-f]{0,4}:){2,}[0-9a-f]{0,4}(?![\w:])")
failures = set()


def flag(path, category):
    # Never print matching sensitive values.
    if path not in ALLOWED and not re.fullmatch(r"Git (?:commit|tag|ref) [0-9a-f]{12}", path) and path != "Git":
        path = "unapproved file " + hashlib.sha256(path.encode()).hexdigest()[:12]
    failures.add(f"{path}: {category}")


def check_content(path, data):
    try:
        content = data.decode("utf-8")
    except UnicodeDecodeError:
        flag(path, "non-text file")
        return
    if "\0" in content:
        flag(path, "binary content")
    for category, pattern in PATTERNS.items():
        if pattern.search(content):
            flag(path, category)
    for pattern in (IPV4, IPV6):
        for match in pattern.finditer(content):
            try:
                ipaddress.ip_address(match.group())
            except ValueError:
                continue
            flag(path, "literal network address")
    return content


def check(path, data, mode=None, historical=False):
    if path not in ALLOWED:
        flag(path, "file is outside the public allowlist")
        return
    if mode and mode not in ("100644", "100755"):
        flag(path, "unsupported Git file mode")
        return
    if path in SCREENSHOTS:
        digest = hashlib.sha256(data).hexdigest()
        if digest != SCREENSHOTS[path] and not (historical and digest in RETIRED_SCREENSHOTS.get(path, ())):
            flag(path, "unreviewed screenshot")
        return
    if path == WRAPPER:
        if hashlib.sha256(data).hexdigest() != WRAPPER_SHA:
            flag(path, "unexpected Gradle wrapper checksum")
        return
    content = check_content(path, data)
    if content is None:
        return
    if path.endswith("AndroidManifest.xml"):
        try:
            manifest = ET.fromstring(content)
            apps = manifest.findall("application")
            if len(apps) != 1:
                flag(path, "expected exactly one application")
                return
            app = apps[0]
            if app.get(ANDROID + "debuggable", "false") != "false":
                flag(path, "debugging enabled in main manifest")
            if app.get(ANDROID + "allowBackup") != "false":
                flag(path, "application backup must be disabled")
            if len(app) != len(COMPONENTS):
                flag(path, "unexpected application children")
            for kind, (name, exported) in COMPONENTS.items():
                entries = app.findall(kind)
                if (len(entries) != 1 or entries[0].get(ANDROID + "name") not in (name, PACKAGE + name)
                        or entries[0].get(ANDROID + "exported") != exported):
                    flag(path, f"unexpected {kind} or export settings")
            permissions = [node.get(ANDROID + "name") for node in manifest
                           if node.tag.startswith("uses-permission")]
            if set(permissions) != PERMISSIONS or len(permissions) != len(PERMISSIONS):
                flag(path, "unexpected or missing permissions")
        except ET.ParseError:
            flag(path, "invalid manifest")


def git(*args):
    return subprocess.check_output(git_command(*args), env=git_environment(), stderr=subprocess.PIPE)


def git_environment():
    # Audit the repository on disk, regardless of caller-supplied Git context.
    return {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}


def git_command(*args):
    return ["git", "--no-replace-objects", "-C", str(ROOT), *args]


def check_metadata(kind, object_id):
    label = f"Git {kind} {object_id[:12]}"
    raw = git("cat-file", kind, object_id).decode("utf-8")
    header, separator, message = raw.partition("\n\n")
    sanitized = []
    identity_count = 0
    for line in header.splitlines():
        if line.startswith(("author ", "committer ", "tagger ")):
            identity_count += 1
            match = re.fullmatch(
                r"(?:author|committer|tagger) (.+) <(?:(?:\d+)\+)?"
                r"([A-Za-z0-9-]+)@users\.noreply\.github\.com> \d+ [+-]\d{4}", line)
            if not match or match.group(1) != match.group(2):
                flag(label, "identity must use matching public username and GitHub noreply email")
            sanitized.append("public identity")
        else:
            sanitized.append(line)
    if identity_count != (2 if kind == "commit" else 1):
        flag(label, "missing or unexpected identity fields")
    check_content(label, ("\n".join(sanitized) + separator + message).encode("utf-8"))


def check_git():
    context = subprocess.run(git_command("rev-parse", "--git-dir"), env=git_environment(),
                             stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if context.returncode != 0:
        if ARGS.staged or (ROOT / ".git").exists() or (ROOT / ".git").is_symlink():
            flag("Git", "cannot resolve repository context")
        return
    if Path(git("rev-parse", "--show-toplevel").decode().strip()).resolve() != ROOT:
        flag("Git", "project is inside another repository; audit that repository before publishing")
        return
    if git("rev-parse", "--is-shallow-repository").strip() != b"false":
        flag("Git", "shallow history prevents a complete audit")
        return
    grafts = Path(git("rev-parse", "--git-path", "info/grafts").decode().strip())
    if not grafts.is_absolute():
        grafts = ROOT / grafts
    if grafts.exists() or grafts.is_symlink():
        flag("Git", "legacy graft file prevents a complete audit")
        return
    # Check the branch name even before its first commit.
    branch = subprocess.run(git_command("symbolic-ref", "-q", "HEAD"), env=git_environment(),
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if branch.returncode == 0:
        check_content("Git", branch.stdout)
    seen = set()
    indexed = set()
    for entry in git("ls-files", "--stage", "-z").split(b"\0"):
        if not entry:
            continue
        metadata, path = entry.split(b"\t", 1)
        mode, blob, stage = metadata.decode().split()
        name = path.decode("utf-8")
        if stage != "0":
            flag(name, "unresolved index conflict")
        check(name, git("cat-file", "blob", blob), mode)
        seen.add((name, blob, mode))
        indexed.add(name)
    if ARGS.staged:
        for missing in ALLOWED - indexed:
            flag(missing, "missing from staged snapshot")
    references = ["--all"]
    head = subprocess.run(git_command("rev-parse", "--verify", "HEAD"), env=git_environment(),
                          stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if head.returncode == 0:
        references.append("HEAD")
    for commit in git("rev-list", *references).decode().splitlines():
        check_metadata("commit", commit)
        for entry in git("ls-tree", "-r", "-z", commit).split(b"\0"):
            if not entry:
                continue
            metadata, path = entry.split(b"\t", 1)
            mode, kind, blob = metadata.decode().split()
            name = path.decode("utf-8")
            if (name, blob, mode) in seen:
                continue
            seen.add((name, blob, mode))
            if kind != "blob":
                flag(name, "unsupported history object")
            else:
                check(name, git("cat-file", "blob", blob), mode, historical=True)
    for line in git("for-each-ref", "--format=%(objectname) %(objecttype) %(refname)").decode().splitlines():
        object_id, kind, name = line.split(maxsplit=2)
        label = "Git ref " + hashlib.sha256(name.encode()).hexdigest()[:12]
        check_content(label, name.encode("utf-8"))
        # Follow nested annotated tags as well as tags directly targeting commits.
        visited = set()
        while kind == "tag" and object_id not in visited:
            visited.add(object_id)
            check_metadata("tag", object_id)
            first_line = git("cat-file", "tag", object_id).splitlines()[0]
            object_id = first_line.split()[1].decode()
            kind = git("cat-file", "-t", object_id).decode().strip()
        if kind != "commit":
            flag("Git", "reference points to a non-commit object")


def check_identity():
    for variable in ("GIT_AUTHOR_IDENT", "GIT_COMMITTER_IDENT"):
        # Honor identity overrides from the invoking commit, including --author.
        ident = subprocess.check_output(["git", "-C", str(ROOT), "var", variable],
                                        stderr=subprocess.PIPE).decode().strip()
        match = re.fullmatch(r"(.+) <(?:\d+\+)?([A-Za-z0-9-]+)@users[.]noreply[.]github[.]com> \d+ [+-]\d{4}", ident)
        if not match or match[1] != match[2]:
            flag("Git", "use a matching public handle and GitHub noreply identity")


def main():
    global ARGS
    parser = argparse.ArgumentParser()
    parser.add_argument("--staged", action="store_true")
    parser.add_argument("--identity", action="store_true")
    parser.add_argument("--message", type=Path)
    ARGS = parser.parse_args()
    found = set()
    pending = [ROOT]
    while pending:
        directory = pending.pop()
        try:
            with os.scandir(directory) as listing:
                entries = list(listing)
        except OSError:
            flag(directory.relative_to(ROOT).as_posix(), "cannot inspect directory")
            continue
        for entry in entries:
            path = Path(entry.path)
            relative = path.relative_to(ROOT).as_posix()
            if relative == ".git":
                continue
            try:
                if entry.is_symlink():
                    flag(relative, "symbolic link is not allowed")
                elif entry.is_dir(follow_symlinks=False):
                    if relative in LOCAL_DIRS:
                        continue  # never exempt the index or history
                    if relative not in ALLOWED_DIRS:
                        flag(relative, "directory is outside the public allowlist")
                    else:
                        pending.append(path)
                elif entry.is_file(follow_symlinks=False):
                    if relative == "local.properties":
                        continue  # Android Studio SDK path, never accepted in Git
                    found.add(relative)
                    if relative not in ALLOWED:
                        flag(relative, "file is outside the public allowlist")
                    else:
                        check(relative, path.read_bytes())
                else:
                    flag(relative, "unsupported filesystem object")
            except OSError:
                flag(relative, "cannot inspect public file")
    for missing in ALLOWED - found:
        flag(missing, "required public file missing")
    try:
        if ARGS.identity:
            check_identity()
        if ARGS.message:
            check_content("Git", ARGS.message.read_bytes())
        check_git()
    except (OSError, ValueError, subprocess.CalledProcessError, UnicodeDecodeError):
        flag("Git", "cannot complete index/history audit")
    if failures:
        for failure in sorted(failures):
            print("FAIL:", failure, file=sys.stderr)
        return 1
    print(f"PASS: {len(found)} approved files; index/history checked when present.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
