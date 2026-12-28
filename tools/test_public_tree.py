"""Exercise the privacy checks against isolated, synthetic repositories."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as ET

SOURCE = Path(__file__).resolve().parents[1]
ENV = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
ENV.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull)
fake_mail = "private" + "@" + "example.org"
handle = "public-example"

with tempfile.TemporaryDirectory() as tmp:
    repo = Path(tmp) / "test"
    shutil.copytree(SOURCE, repo, ignore=shutil.ignore_patterns(
        ".git", ".gradle", "build", ".idea", "local.properties", "__pycache__"))

    def git(*args):
        subprocess.run(["git", *args], cwd=repo, env=ENV, check=True,
                       stdout=subprocess.PIPE, stderr=subprocess.PIPE)

    def scan(should_pass, **extra):
        result = subprocess.run(["python3", "tools/check_public_tree.py", "--identity", "--staged"],
                                cwd=repo, env={**ENV, **extra}, capture_output=True)
        if (result.returncode == 0) != should_pass or fake_mail.encode() in result.stderr:
            raise AssertionError("Unexpected privacy result")

    git("init", "-q", "-b", "main")
    git("config", "user.name", handle)
    git("config", "user.email", "123+" + handle + "@" + "users.noreply.github.com")
    git("add", ".")
    scan(True)
    git("commit", "-qm", "Test fixture")
    scan(True)
    scan(False, GIT_AUTHOR_EMAIL=fake_mail)
    scan(False, GIT_COMMITTER_NAME="private")
    (repo / "local.properties").write_text("sdk.dir=example")
    scan(True)
    git("add", "-f", "local.properties")
    scan(False)
    git("reset", "-q", "HEAD", "--", "local.properties")
    unknown = repo / fake_mail
    unknown.write_text("test")
    scan(False)
    unknown.unlink()
    unknown.symlink_to("README.md")
    scan(False)
    unknown.unlink()
    screenshot = repo / "docs/dashboard.png"
    with screenshot.open("ab") as stream:
        stream.write(b"unreviewed")
    scan(False)
    git("restore", "--", "docs/dashboard.png")
    wrapper = repo / "gradle/wrapper/gradle-wrapper.jar"
    wrapper.write_bytes(b"invalid")
    scan(False)
    git("restore", "--", "gradle/wrapper/gradle-wrapper.jar")
    manifest = repo / "app/src/main/AndroidManifest.xml"
    source_manifest = manifest.read_bytes()
    android = "{http://schemas.android.com/apk/res/android}"
    for kind in ("permission", "receiver", "provider", "service", "backup"):
        root = ET.fromstring(source_manifest)
        app = root.find("application")
        if kind == "permission":
            ET.SubElement(root, "uses-permission-sdk-23", {android + "name": "android.permission.INTERNET"})
        elif kind == "receiver":
            app.find("receiver").set(android + "exported", "true")
        elif kind == "provider":
            ET.SubElement(app, "provider", {android + "exported": "false"})
        elif kind == "service":
            app.remove(app.find("service"))
        elif kind == "backup":
            app.set(android + "allowBackup", "true")
        manifest.write_bytes(ET.tostring(root))
        scan(False)
    manifest.write_bytes(source_manifest)
    scan(True)
    with (repo / "README.md").open("a") as stream:
        stream.write(fake_mail)
    git("add", "README.md")
    git("restore", "--source=HEAD", "--worktree", "README.md")
    scan(False)
    git("restore", "--staged", "README.md")
    git("tag", "-a", "test", "-m", fake_mail)
    scan(False)
    git("tag", "-d", "test")
    git("commit", "--allow-empty", "-qm", fake_mail)
    scan(False)
    print("PASS: identities, local-only files, symlinks, screenshots, wrapper, manifest, index, tags and history")
