#!/usr/bin/env python3
"""Package gdrivestream.koplugin into install-ready release ZIP archives."""

import os
import zipfile

PROJECT_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
PLUGIN_DIR = os.path.join(PROJECT_ROOT, "gdrivestream.koplugin")
DIST_DIR = os.path.join(PROJECT_ROOT, "dist")
PLUGIN_ZIP = os.path.join(DIST_DIR, "gdrivestream.koplugin.zip")
RELEASE_ZIP = os.path.join(DIST_DIR, "GDriveStream-release.zip")

EXTRA_RELEASE_FILES = [
    "README.md",
    "LICENSE",
    os.path.join("tools", "gdrive_auth.py"),
]

# Web-reader assets are mirrored into the plugin so the Kindle LAN page can
# serve the same reader engine and PWA shell as the hosted site.
WEB_ASSET_DIRS = [
    (os.path.join("docs", "vendor"), "vendor"),
    (os.path.join("docs", "icons"), "icons"),
]
WEB_ASSET_FILES = ["manifest.json", "sw.js", "privacy.html"]


def main():
    os.makedirs(DIST_DIR, exist_ok=True)
    plugin_entries = []
    with zipfile.ZipFile(PLUGIN_ZIP, "w", compression=zipfile.ZIP_DEFLATED) as pzf, \
         zipfile.ZipFile(RELEASE_ZIP, "w", compression=zipfile.ZIP_DEFLATED) as rzf:
        for root, _, files in os.walk(PLUGIN_DIR):
            for fname in sorted(files):
                if fname.endswith((".pyc", ".tmp", ".bak")) or fname.startswith("."):
                    continue
                full_path = os.path.join(root, fname)
                rel = os.path.relpath(full_path, PROJECT_ROOT).replace("\\", "/")
                assert rel.startswith("gdrivestream.koplugin/"), f"Unexpected path: {rel}"
                pzf.write(full_path, arcname=rel)
                rzf.write(full_path, arcname=rel)
                plugin_entries.append(rel)

        for src_rel, dst_rel in WEB_ASSET_DIRS:
            src_dir = os.path.join(PROJECT_ROOT, src_rel)
            if not os.path.isdir(src_dir):
                continue
            for root, _, files in os.walk(src_dir):
                for fname in sorted(files):
                    if fname.endswith((".map", ".tmp", ".bak")) or fname.startswith("."):
                        continue
                    full_path = os.path.join(root, fname)
                    inner = os.path.relpath(full_path, src_dir).replace("\\", "/")
                    rel = f"gdrivestream.koplugin/{dst_rel}/{inner}"
                    pzf.write(full_path, arcname=rel)
                    rzf.write(full_path, arcname=rel)
                    plugin_entries.append(rel)

        for fname in WEB_ASSET_FILES:
            full_path = os.path.join(PROJECT_ROOT, "docs", fname)
            if not os.path.exists(full_path):
                continue
            rel = f"gdrivestream.koplugin/{fname}"
            pzf.write(full_path, arcname=rel)
            rzf.write(full_path, arcname=rel)
            plugin_entries.append(rel)

        extras_written = 0
        for rel_extra in EXTRA_RELEASE_FILES:
            full_extra = os.path.join(PROJECT_ROOT, rel_extra)
            if os.path.exists(full_extra):
                rzf.write(full_extra, arcname=rel_extra.replace("\\", "/"))
                extras_written += 1

    print(f"Created {PLUGIN_ZIP} ({len(plugin_entries)} files)")
    print(f"Created {RELEASE_ZIP} ({len(plugin_entries) + extras_written} files)")


if __name__ == "__main__":
    main()
