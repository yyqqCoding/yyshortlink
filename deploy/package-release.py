#!/usr/bin/env python3
"""Create a credential-free incremental release archive from existing build outputs."""

from __future__ import annotations

import hashlib
import re
import sys
import tempfile
import zipfile
from datetime import datetime, timezone
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
APP_JAR = ROOT / "backend" / "target" / "jobb-shortlink-1.0.0.jar"
WEB = ROOT / "frontend" / "dist"
INSTALLER = ROOT / "deploy" / "install-incremental-release.sh"
REQUIRED_WEB_FILES = ("index.html", "app.js", "style.css")


def build_release(output: Path, release_id: str) -> None:
    if not re.fullmatch(r"[0-9]{8}T[0-9]{6}Z", release_id):
        raise ValueError("Release ID must use UTC format YYYYMMDDTHHMMSSZ")
    if not APP_JAR.is_file() or not WEB.is_dir():
        raise FileNotFoundError("Build outputs are missing. Package backend and build frontend first.")
    for name in REQUIRED_WEB_FILES:
        if not (WEB / name).is_file():
            raise FileNotFoundError(f"Missing frontend build output: {name}")
    if not INSTALLER.is_file():
        raise FileNotFoundError(f"Missing release helper: {INSTALLER.name}")

    entries = {
        "app.jar": APP_JAR.read_bytes(),
        **{f"web/{name}": (WEB / name).read_bytes() for name in REQUIRED_WEB_FILES},
    }
    manifest = "".join(
        f"{hashlib.sha256(content).hexdigest()}  {name}\n"
        for name, content in sorted(entries.items())
    )
    output.parent.mkdir(parents=True, exist_ok=True)
    temp_path: Path | None = None
    try:
        with tempfile.NamedTemporaryFile(prefix=output.name + ".", suffix=".part", dir=output.parent, delete=False) as temp:
            temp_path = Path(temp.name)
        with zipfile.ZipFile(temp_path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as release:
            for name, content in entries.items():
                release.writestr(name, content)
            release.writestr("SHA256SUMS", manifest)
            release.write(INSTALLER, "install-incremental-release.sh")
            release.writestr("RELEASE-ID", release_id + "\n")
        with zipfile.ZipFile(temp_path) as release:
            corrupt = release.testzip()
            if corrupt:
                raise zipfile.BadZipFile(f"Release archive entry failed integrity check: {corrupt}")
        temp_path.replace(output)
    finally:
        if temp_path is not None:
            temp_path.unlink(missing_ok=True)


if __name__ == "__main__":
    if len(sys.argv) not in (1, 3):
        raise SystemExit("Usage: package-release.py [OUTPUT.zip RELEASE_ID]")
    release_id = sys.argv[2] if len(sys.argv) == 3 else datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    output = Path(sys.argv[1]) if len(sys.argv) == 3 else ROOT / "deploy" / f"release-{release_id}.zip"
    try:
        build_release(output, release_id)
    except (OSError, ValueError, zipfile.BadZipFile) as exc:
        raise SystemExit(str(exc)) from exc
    print(f"Created {output} ({output.stat().st_size} bytes), release {release_id}")
