#!/usr/bin/env python3
"""
Zero-dependency OAuth 2.0 helper for Google Drive Stream (gdrivestream.koplugin).

Signs into Google Drive in your desktop browser using OAuth 2.0 + PKCE (loopback),
generates `gdrivestream_auth.json` for your Kindle/KOReader, and can optionally push
the credentials straight to your Kindle over Wi-Fi via the plugin's Wi-Fi Setup Portal.

Usage:
  python3 tools/gdrive_auth.py --client-secret-file client_secret.json
  python3 tools/gdrive_auth.py --client-secret-file client_secret.json --folder "https://drive.google.com/drive/folders/..."
  python3 tools/gdrive_auth.py --client-secret-file client_secret.json --push "http://192.168.1.42:8765/?pin=123456"
"""

import argparse
import base64
import glob
import hashlib
import http.server
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
import threading
import urllib.error
import urllib.parse
import urllib.request
import webbrowser

AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
SCOPE_READONLY = "https://www.googleapis.com/auth/drive.readonly"
SCOPE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"


def parse_folder_id(raw: str) -> str:
    s = (raw or "").strip()
    if not s or s.lower() in ("root", "my drive"):
        return "root"
    m = re.search(r"/folders/([A-Za-z0-9_-]{10,})", s)
    if m:
        return m.group(1)
    m = re.search(r"[?&]id=([A-Za-z0-9_-]{10,})", s)
    if m:
        return m.group(1)
    if re.fullmatch(r"[A-Za-z0-9_-]{10,}", s):
        return s
    raise ValueError(f"Invalid Google Drive folder URL or Folder ID: {raw!r}")


def find_client_secret_file() -> str | None:
    """Auto-detect a downloaded client_secret*.json in cwd or script parent folder."""
    search_dirs = [os.getcwd(), os.path.dirname(os.path.abspath(__file__)), os.path.dirname(os.path.dirname(os.path.abspath(__file__)))]
    seen = set()
    for d in search_dirs:
        if not d or d in seen:
            continue
        seen.add(d)
        for pattern in ("client_secret*.json", "client_secrets*.json"):
            matches = sorted(glob.glob(os.path.join(d, pattern)))
            if matches:
                return matches[0]
    return None


def load_client_credentials(args):
    client_id = (args.client_id or "").strip()
    client_secret = (args.client_secret or "").strip()

    secret_path = args.client_secret_file
    if not secret_path and not client_id:
        detected = find_client_secret_file()
        if detected:
            print(f"[INFO] Found client secret file: {detected}")
            secret_path = detected

    if secret_path:
        with open(secret_path, "r", encoding="utf-8") as fh:
            data = json.load(fh)
        section = data.get("installed") or data.get("web") or data
        client_id = section.get("client_id", client_id).strip()
        client_secret = section.get("client_secret", client_secret).strip()

    if not client_id:
        client_id = input("Google OAuth Client ID: ").strip()
    if not client_secret:
        client_secret = input("Google OAuth Client Secret (leave blank if none): ").strip()

    if not client_id:
        raise ValueError(
            "OAuth Client ID is required. Pass --client-secret-file path/to/client_secret.json"
        )
    return client_id, client_secret


def generate_pkce_pair():
    verifier = base64.urlsafe_b64encode(secrets.token_bytes(32)).rstrip(b"=").decode("ascii")
    digest = hashlib.sha256(verifier.encode("ascii")).digest()
    challenge = base64.urlsafe_b64encode(digest).rstrip(b"=").decode("ascii")
    return verifier, challenge


def try_open_browser(url: str) -> bool:
    """Attempt to open URL in a GUI browser, including WSL / Linux / macOS / Windows fallbacks."""
    try:
        if webbrowser.open(url, new=2):
            return True
    except Exception:
        pass

    # WSL & cross-platform CLI fallbacks when Python's webbrowser returns False
    for cmd in (
        ["wslview", url],
        ["cmd.exe", "/c", "start", "", url.replace("&", "^&")],
        ["xdg-open", url],
        ["open", url],
    ):
        exe = shutil.which(cmd[0])
        if exe:
            try:
                rc = subprocess.run(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5).returncode
                if rc == 0:
                    return True
            except Exception:
                pass
    return False


def extract_code_from_input(raw: str) -> str:
    s = (raw or "").strip()
    if "code=" in s:
        parsed = urllib.parse.urlparse(s if "://" in s else ("http://localhost/?" + s.lstrip("?")))
        qs = urllib.parse.parse_qs(parsed.query)
        if qs.get("code"):
            return qs["code"][0]
    return s


def run_oauth_loopback(client_id: str, client_secret: str, scopes: list[str], manual: bool = False) -> dict:
    state = secrets.token_urlsafe(16)
    verifier, challenge = generate_pkce_pair()
    result = {"code": None, "error": None}
    done = threading.Event()

    class CallbackHandler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            parsed = urllib.parse.urlparse(self.path)
            if parsed.path != "/callback":
                # Ignore browser requests like /favicon.ico instead of aborting OAuth!
                self.send_response(404)
                self.end_headers()
                return
            params = urllib.parse.parse_qs(parsed.query)
            if params.get("state", [None])[0] != state:
                result["error"] = "OAuth state mismatch"
                body = b"<h2>Authorization failed: state mismatch.</h2>"
            elif "error" in params:
                result["error"] = params["error"][0]
                body = f"<h2>Authorization denied: {result['error']}</h2>".encode("utf-8")
            elif "code" in params:
                result["code"] = params["code"][0]
                body = (
                    b"<h2>Google Drive authorized!</h2>"
                    b"<p>You can close this browser tab and return to the terminal.</p>"
                )
            else:
                result["error"] = "Missing authorization code"
                body = b"<h2>Missing authorization code.</h2>"

            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            done.set()

        def log_message(self, format, *args):
            pass

    server = http.server.HTTPServer(("127.0.0.1", 0), CallbackHandler)
    server.timeout = 0.5
    port = server.server_address[1]
    redirect_uri = f"http://127.0.0.1:{port}/callback"

    query = urllib.parse.urlencode({
        "client_id": client_id,
        "redirect_uri": redirect_uri,
        "response_type": "code",
        "scope": " ".join(scopes),
        "access_type": "offline",
        "prompt": "consent",
        "state": state,
        "code_challenge": challenge,
        "code_challenge_method": "S256",
    })
    auth_url = f"{AUTH_ENDPOINT}?{query}"

    def serve_loop():
        while not done.is_set():
            server.handle_request()

    t = threading.Thread(target=serve_loop, daemon=True)
    t.start()

    opened = False if manual else try_open_browser(auth_url)
    print("\n" + "=" * 68)
    if opened:
        print("Opened Google sign-in in your browser.")
    else:
        print("Could not open a browser automatically on this machine/terminal.")
    print("Open this URL in ANY browser (your PC or phone) and approve access:\n")
    print(f"  {auth_url}\n")
    print("=" * 68)

    if opened:
        print("Waiting for Google sign-in callback in browser… (Ctrl+C to cancel)")
        try:
            while not done.wait(timeout=0.5):
                pass
        except KeyboardInterrupt:
            done.set()
            server.server_close()
            raise RuntimeError("Cancelled by user.")
    else:
        print(
            "After clicking Allow, if the callback doesn't auto-complete (or opens an\n"
            "'Unable to connect' 127.0.0.1 page in another browser), copy the FULL\n"
            "redirected URL from the address bar and paste it below:\n"
        )
        # Allow either the background loopback server OR manual paste to succeed
        paste_box = {"val": None}

        def read_paste():
            try:
                paste_box["val"] = input("Paste redirected URL (or code) here: ").strip()
                done.set()
            except EOFError:
                pass

        rt = threading.Thread(target=read_paste, daemon=True)
        rt.start()
        while not done.wait(timeout=0.5):
            pass
        if result["code"] is None and paste_box["val"]:
            extracted = extract_code_from_input(paste_box["val"])
            if extracted:
                result["code"] = extracted

    done.set()
    try:
        server.server_close()
    except Exception:
        pass

    if result["error"]:
        raise RuntimeError(f"OAuth failed: {result['error']}")
    if not result["code"]:
        raise RuntimeError("No OAuth authorization code received.")

    token_params = {
        "client_id": client_id,
        "code": result["code"],
        "code_verifier": verifier,
        "grant_type": "authorization_code",
        "redirect_uri": redirect_uri,
    }
    if client_secret:
        token_params["client_secret"] = client_secret

    req = urllib.request.Request(
        TOKEN_ENDPOINT,
        data=urllib.parse.urlencode(token_params).encode("utf-8"),
        headers={"Content-Type": "application/x-www-form-urlencoded"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            token_data = json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        err_body = e.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"Token exchange failed ({e.code}): {err_body}") from e

    if not token_data.get("refresh_token"):
        raise RuntimeError(
            "Google did not return a refresh_token. Try revoking prior app access in your "
            "Google Account security settings and re-running."
        )
    return token_data


def push_to_kindle(portal_url: str, payload: dict):
    url = (portal_url or "").strip()
    if url and "://" not in url:
        url = "http://" + url
    parsed = urllib.parse.urlparse(url)
    qs = urllib.parse.parse_qs(parsed.query)
    pin = qs.get("pin", [""])[0]
    if not pin:
        raise ValueError("Kindle portal URL must include ?pin=XXXXXX from the Kindle screen.")
    api_url = urllib.parse.urlunparse((
        parsed.scheme or "http",
        parsed.netloc,
        "/api/config",
        "",
        urllib.parse.urlencode({"pin": pin}),
        "",
    ))
    body = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        api_url,
        data=body,
        headers={
            "Content-Type": "application/json",
            "X-GDS-Pin": pin,
        },
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        resp_body = resp.read().decode("utf-8", errors="replace")
        if resp.status != 200:
            raise RuntimeError(f"Kindle returned HTTP {resp.status}: {resp_body}")
        return json.loads(resp_body)


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Authorize Google Drive for KOReader gdrivestream.koplugin (zero local book downloads)."
    )
    parser.add_argument("--client-secret-file", help="Path to Google Cloud Desktop OAuth JSON file")
    parser.add_argument("--client-id", help="Google OAuth Client ID")
    parser.add_argument("--client-secret", help="Google OAuth Client Secret")
    parser.add_argument(
        "--folder",
        default="root",
        help="Optional Google Drive Folder URL or ID to link (default: 'root' for entire My Drive)",
    )
    parser.add_argument(
        "--sync-progress",
        action="store_true",
        help="Request hidden drive.appdata scope to sync reading & audiobook progress across devices (enabled by default)",
    )
    parser.add_argument(
        "--no-sync-progress",
        action="store_true",
        help="Disable drive.appdata sync scope and use drive.readonly only",
    )
    parser.add_argument(
        "--output",
        default="gdrivestream_auth.json",
        help="Output JSON file path (default: gdrivestream_auth.json)",
    )
    parser.add_argument(
        "--push",
        help="Optional Kindle Wi-Fi Setup Portal URL (e.g. http://192.168.1.42:8765/?pin=123456) to push wirelessly",
    )
    parser.add_argument(
        "--no-browser",
        action="store_true",
        help="Do not auto-open browser; print URL and allow pasting the redirected callback URL",
    )
    args = parser.parse_args(argv)

    folder_id = parse_folder_id(args.folder)
    client_id, client_secret = load_client_credentials(args)
    enable_sync = not args.no_sync_progress
    scopes = [SCOPE_READONLY]
    if enable_sync:
        scopes.append(SCOPE_APPDATA)

    token_data = run_oauth_loopback(client_id, client_secret, scopes, manual=args.no_browser)

    payload = {
        "auth_mode": "oauth",
        "client_id": client_id,
        "client_secret": client_secret,
        "refresh_token": token_data["refresh_token"],
        "root_folder_id": folder_id,
        "sync_progress_to_drive": bool(enable_sync),
    }

    with open(args.output, "w", encoding="utf-8") as fh:
        json.dump(payload, fh, indent=2)
    try:
        os.chmod(args.output, 0o600)
    except Exception:
        pass
    print(f"\n[OK] Saved credentials to {args.output}")

    if args.push:
        print(f"Pushing credentials wirelessly to Kindle at {args.push} …")
        res = push_to_kindle(args.push, payload)
        print(f"[OK] Kindle responded: {res}")
    else:
        print("\nNext step (choose one):")
        print("  A) Wi-Fi (no USB): Open Tools -> Google Drive Stream -> Connect via Phone/PC Browser")
        print(f"     on your Kindle, then pick/paste {args.output} and click Save to Kindle.")
        print(f"  B) USB: Copy {args.output} into your Kindle's koreader/settings/ folder,")
        print("     then tap Tools -> Google Drive Stream -> Setup & Settings -> Import gdrivestream_auth.json.")


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print(f"Error: {exc}", file=sys.stderr)
        sys.exit(1)
