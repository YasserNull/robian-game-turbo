"""Packs the app's own in-game menu, taken from the app's APK, for a game."""

from __future__ import annotations

import gzip
import io
import re
import zipfile
from pathlib import Path

import apkzip
import axml

ENTRY = "Lcom/yassernull/robiangameturbo/core/embed/EmbeddedMenu;"
# What the menu needs. The app's engine and the virtual environment's files stay out.
WANTED = re.compile(r"AndroidManifest\.xml|resources\.arsc|classes\d*\.dex|res/.+|assets/config\.json|META-INF/services/.+|"
                    r"lib/(?:arm64-v8a|armeabi-v7a)/libandroidx\.graphics\.path\.so")


class MenuError(RuntimeError):
    pass


def newest_app(root: Path) -> Path | None:
    """The app's last build, unless its sources changed since."""
    built = [path for path in (root / "app/build/outputs/apk").glob("*/*.apk") if path.parent.name in ("debug", "release")]
    if not built:
        return None
    apk = max(built, key=lambda path: path.stat().st_mtime)
    sources = [root / "app/build.gradle.kts", *(path for path in (root / "app/src/main").rglob("*") if path.is_file())]
    return apk if apk.stat().st_mtime >= max(path.stat().st_mtime for path in sources) else None


def package(app: Path) -> str:
    """The app's package, as its manifest names it."""
    with zipfile.ZipFile(app) as apk:
        manifest = axml.Manifest(apk.read("AndroidManifest.xml"))
    return str(manifest.value(manifest.first("manifest"), "package"))


def pack(app: Path) -> bytes:
    """Files are stored plain and aligned, so that Android maps them, and the whole is compressed for the way."""
    with zipfile.ZipFile(app) as apk:
        files = {name: apk.read(name) for name in sorted(apk.namelist()) if WANTED.fullmatch(name)}
    if not any(name.endswith(".dex") and ENTRY.encode() in data for name, data in files.items()):
        raise MenuError(f"{app.name} has no in-game menu for games: build the app from these sources")
    if "resources.arsc" not in files:
        raise MenuError(f"{app.name} has no resources")
    out = io.BytesIO()
    apkzip.write(out, files)
    # No time in the header: the same app gives the same bytes.
    return gzip.compress(out.getvalue(), 6, mtime=0)
