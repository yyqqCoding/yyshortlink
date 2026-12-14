from pathlib import Path
import os
import sys
import zipfile
from pathlib import PurePosixPath


def patch_jar(source_jar: Path, updates_zip: Path, output_jar: Path) -> None:
    managed_prefix = "BOOT-INF/classes/"
    with zipfile.ZipFile(updates_zip) as updates:
        replacements = {}
        for item in updates.infolist():
            if item.is_dir():
                continue
            relative = item.filename.replace("\\", "/")
            path = PurePosixPath(relative)
            if path.is_absolute() or any(part in ("", ".", "..") for part in relative.split("/")):
                raise ValueError("Unsafe update archive entry: " + item.filename)
            name = managed_prefix + path.as_posix()
            if name in replacements:
                raise ValueError("Duplicate update archive entry: " + item.filename)
            replacements[name] = updates.read(item)
    if not replacements:
        raise ValueError("Class update archive is empty")

    temporary = output_jar.with_suffix(output_jar.suffix + ".part")
    try:
        with zipfile.ZipFile(source_jar) as source, zipfile.ZipFile(temporary, "w") as target:
            source_names = set(source.namelist())
            for entry in source.infolist():
                if entry.filename.startswith(managed_prefix) and entry.filename not in replacements:
                    continue
                target.writestr(entry, replacements.get(entry.filename, source.read(entry)))
            for name, content in replacements.items():
                if name not in source_names:
                    target.writestr(name, content)
        os.replace(temporary, output_jar)
    finally:
        temporary.unlink(missing_ok=True)


if __name__ == "__main__":
    if len(sys.argv) != 4:
        raise SystemExit("Usage: patch-class.py SOURCE.jar UPDATES.zip OUTPUT.jar")
    patch_jar(Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3]))
