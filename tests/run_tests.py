#!/usr/bin/env python3
"""Full test runner: LuaJIT compile + unit/integration tests + Python helper & packaging tests."""

import glob
import http.server
import json
import os
import subprocess
import sys
import threading
import zipfile

PROJECT_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
PLUGIN_DIR = os.path.join(PROJECT_ROOT, "gdrivestream.koplugin")
sys.path.insert(0, os.path.join(PROJECT_ROOT, "tools"))

import gdrive_auth


def test_lua_compile():
    print("=== 1. LuaJIT syntax/bytecode compilation check ===")
    lua_files = sorted(glob.glob(os.path.join(PLUGIN_DIR, "**", "*.lua"), recursive=True))
    assert lua_files, "No .lua files found"
    for path in lua_files:
        subprocess.run(["luajit", "-bl", path], stdout=subprocess.DEVNULL, check=True)
        print(f"  [OK] {os.path.relpath(path, PROJECT_ROOT)}")


def test_lua_suite():
    print("\n=== 2. LuaJIT unit & integration suite ===")
    subprocess.run(
        ["luajit", os.path.join(PROJECT_ROOT, "tests", "run_tests.lua"), PLUGIN_DIR],
        check=True,
    )


def test_python_auth_helper():
    print("\n=== 3. Python OAuth helper (tools/gdrive_auth.py) tests ===")
    assert gdrive_auth.parse_folder_id("") == "root"
    assert gdrive_auth.parse_folder_id("root") == "root"
    assert (
        gdrive_auth.parse_folder_id("https://drive.google.com/drive/folders/1TestFolder123456?usp=sharing")
        == "1TestFolder123456"
    )
    assert gdrive_auth.parse_folder_id("https://drive.google.com/open?id=1OpenFolder987654") == "1OpenFolder987654"

    verifier, challenge = gdrive_auth.generate_pkce_pair()
    assert len(verifier) >= 43 and len(challenge) >= 43 and verifier != challenge

    # Test push_to_kindle against an ephemeral local mock server
    received = {}

    class Handler(http.server.BaseHTTPRequestHandler):
        def do_POST(self):
            length = int(self.headers.get("Content-Length", "0"))
            received["path"] = self.path
            received["pin"] = self.headers.get("X-GDS-Pin")
            received["body"] = json.loads(self.rfile.read(length).decode("utf-8"))
            resp = b'{"ok":true,"message":"Saved to Kindle"}'
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(resp)))
            self.end_headers()
            self.wfile.write(resp)

        def log_message(self, format, *args):
            pass

    srv = http.server.HTTPServer(("127.0.0.1", 0), Handler)
    port = srv.server_address[1]
    t = threading.Thread(target=srv.handle_request, daemon=True)
    t.start()

    assert (
        gdrive_auth.extract_code_from_input("http://127.0.0.1:1234/callback?state=abc&code=4%2F0TestCode&scope=x")
        == "4/0TestCode"
    )
    assert gdrive_auth.extract_code_from_input("raw-code-123") == "raw-code-123"

    res = gdrive_auth.push_to_kindle(
        f"127.0.0.1:{port}/?pin=654321",
        {"auth_mode": "oauth", "client_id": "cid", "refresh_token": "rt"},
    )
    t.join(timeout=5)
    srv.server_close()

    assert res["ok"] is True
    assert received["pin"] == "654321"
    assert received["body"]["refresh_token"] == "rt"
    print("  [OK] parse_folder_id, PKCE generation, code extraction, and Wi-Fi push_to_kindle")


def test_packaging():
    print("\n=== 4. Plugin ZIP packaging check ===")
    subprocess.run([sys.executable, os.path.join(PROJECT_ROOT, "scripts", "package_plugin.py")], check=True)
    plugin_zip = os.path.join(PROJECT_ROOT, "dist", "gdrivestream.koplugin.zip")
    with zipfile.ZipFile(plugin_zip, "r") as zf:
        names = set(zf.namelist())
    for required in (
        "gdrivestream.koplugin/_meta.lua",
        "gdrivestream.koplugin/main.lua",
        "gdrivestream.koplugin/gds_config.lua",
        "gdrivestream.koplugin/gds_providers.lua",
        "gdrivestream.koplugin/gds_volume_slider.lua",
        "gdrivestream.koplugin/gds_tags.lua",
        "gdrivestream.koplugin/gds_ram_buffer.lua",
        "gdrivestream.koplugin/gds_api.lua",
        "gdrivestream.koplugin/gds_progress.lua",
        "gdrivestream.koplugin/gds_web_setup.lua",
        "gdrivestream.koplugin/gds_phone_companion.lua",
        "gdrivestream.koplugin/phone_player.html",
        "gdrivestream.koplugin/gds_browser.lua",
        "gdrivestream.koplugin/gds_library_hook.lua",
    ):
        assert required in names, f"Missing from plugin ZIP: {required}"
    for pwa_file in ("index.html", "sw.js", "manifest.json"):
        p = os.path.join(PROJECT_ROOT, "docs", pwa_file)
        assert os.path.isfile(p) and os.path.getsize(p) > 0, f"Missing docs/{pwa_file}"
    print(f"  [OK] {plugin_zip} verified ({len(names)} entries, clean top-level gdrivestream.koplugin/)")


if __name__ == "__main__":
    test_lua_compile()
    test_lua_suite()
    test_python_auth_helper()
    test_packaging()
    print("\nALL CHECKS PASSED!")
