"""Sign the release APK locally. The build and CI never need the signing key."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

sys.dont_write_bytecode = True
from check_apks import RELEASE, ROOT, UNSIGNED, checksum, inspect, tools_dir


def outside(path):
    path = path.expanduser().resolve()
    if ROOT == path or ROOT in path.parents:
        raise SystemExit("Use a directory outside the checkout.")
    return path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    out = outside(parser.parse_args().output)
    if out.exists():
        raise SystemExit("Choose a new release directory.")
    names = ("BRAVIA_KEYSTORE", "BRAVIA_ALIAS", "BRAVIA_STORE_PASS", "BRAVIA_KEY_PASS")
    missing = [name for name in names if not os.environ.get(name)]
    if missing:
        raise SystemExit("Missing environment variables: " + ", ".join(missing))
    # Only the signer process needs these environment variables.
    credentials = {name: os.environ.pop(name) for name in names}
    store = outside(Path(credentials["BRAVIA_KEYSTORE"]))
    if not store.is_file():
        raise SystemExit("The signing keystore does not exist.")
    out.parent.mkdir(parents=True, exist_ok=True)
    signer = tools_dir() / "apksigner"
    with tempfile.TemporaryDirectory(dir=out.parent) as directory:
        staging = Path(directory)
        source = staging / "unsigned.apk"
        shutil.copyfile(UNSIGNED, source)
        inspect(source, False)
        output = staging / RELEASE
        subprocess.run([signer, "sign", "--ks", store, "--ks-key-alias", credentials["BRAVIA_ALIAS"],
                        "--ks-pass", "env:BRAVIA_STORE_PASS", "--key-pass", "env:BRAVIA_KEY_PASS",
                        "--v4-signing-enabled", "false", "--out", output, source],
                       env={**os.environ, **credentials}, check=True)
        source.unlink()
        inspect(output, True)
        (staging / "SHA256SUMS").write_bytes(checksum(output).encode("ascii"))
        staging.rename(out)


if __name__ == "__main__":
    main()
