# Publisher One-Time Setup Guide (Zero-Config APK & Plugin)

Follow these steps **once** as the app publisher so **any end user** can install `gdrivestream.koplugin` + `GDriveStream-Audio.apk` and simply tap **Log in with Google -> Scan Kindle QR**, without creating a Google Cloud Project.

---

## Step 1: Create Your Permanent Release Keystore (5 minutes)

A stable signing keystore ensures every APK update has the exact same **SHA-1** so Google Play Services keeps recognizing your app.

```bash
keytool -genkeypair -v \
  -keystore gdrivestream-release.jks \
  -alias gdrivestream \
  -keyalg RSA -keysize 2048 -validity 10000
```

Print the **SHA-1** fingerprint and keep `gdrivestream-release.jks` safe (**never commit `.jks` to git**):

```bash
keytool -list -v -keystore gdrivestream-release.jks -alias gdrivestream | grep SHA1
```

Convert it to Base64 if using GitHub Actions:

```bash
base64 -w0 gdrivestream-release.jks   # Linux (use `base64 -i gdrivestream-release.jks` on macOS)
```

---

## Step 2: Create ONE Google Cloud Project & OAuth Clients

1. Go to [Google Cloud Console](https://console.cloud.google.com/) and create a project (e.g., `GDriveStream`).
2. Enable **Google Drive API** under **APIs & Services -> Library**.
3. Configure **Google Auth Platform / OAuth Consent Screen**:
   - User Type: **External**.
   - App Name: `GDriveStream Audio`.
   - Homepage URL: `https://<your-github-username>.github.io/gdrivestream.koplugin/`
   - Privacy Policy URL: `https://<your-github-username>.github.io/gdrivestream.koplugin/privacy.html` *(included in [`docs/privacy.html`](privacy.html))*.
   - Authorized Domain: `<your-github-username>.github.io`.
   - Scopes (`Data Access`):
     - `https://www.googleapis.com/auth/drive.readonly`
     - `https://www.googleapis.com/auth/drive.appdata`
4. Create **two OAuth Client IDs** in the **same project** (**Clients -> Create Client**):
   - **Client A (Android):**
     - Application type: **Android**
     - Package name: `com.gdrivestream.audio`
     - SHA-1 certificate fingerprint: paste the `SHA1` from Step 1.
   - **Client B (Web application):**
     - Application type: **Web application**
     - Name: `GDriveStream Token Broker`
     - Copy the **Client ID** and **Client Secret** (no redirect URIs required for Play Services `serverAuthCode`).

---

## Step 3: Deploy the Stateless OAuth Broker (`tools/cloudflare-oauth-worker`)

Why? Google requires your Web `client_secret` when minting refresh tokens, and a public APK/plugin must **not** hardcode confidential secrets. This tiny free Cloudflare Worker attaches `WEB_CLIENT_SECRET` in memory and stores **zero user data**.

```bash
cd tools/cloudflare-oauth-worker
npx wrangler login
npx wrangler secret put WEB_CLIENT_ID      # paste Web Client ID from Step 2
npx wrangler secret put WEB_CLIENT_SECRET  # paste Web Client Secret from Step 2
npx wrangler deploy
```

Note your deployed Worker URL (for example: `https://gdrivestream-oauth.<subdomain>.workers.dev`).

---

## Step 4: Configure GitHub Actions to Build Your Public APK

In your GitHub repository go to **Settings -> Secrets and variables -> Actions**:

### Variables (`Variables` tab)
- `GDS_WEB_CLIENT_ID` = `<your Web Client ID>`
- `GDS_TOKEN_PROXY_URL` = `https://gdrivestream-oauth.<subdomain>.workers.dev`

### Secrets (`Secrets` tab)
- `GDS_KEYSTORE_BASE64` = `<base64 of gdrivestream-release.jks>`
- `GDS_KEYSTORE_PASS` = `<your keystore password>`
- `GDS_KEY_ALIAS` = `gdrivestream`
- `GDS_KEY_PASS` = `<your key password>`

Run the **Build Android APK** workflow (or push a commit to `main`). The resulting `app-release.apk` has your `WEB_CLIENT_ID`, `TOKEN_PROXY_URL`, and release signature baked in—users never enter any IDs or keys.

*(To build the same release APK locally instead:)*
```bash
cd android
GDS_WEB_CLIENT_ID="..." \
GDS_TOKEN_PROXY_URL="https://gdrivestream-oauth.<subdomain>.workers.dev" \
GDS_KEYSTORE_PATH="/path/to/gdrivestream-release.jks" \
GDS_KEYSTORE_PASS="..." GDS_KEY_ALIAS="gdrivestream" GDS_KEY_PASS="..." \
gradle assembleRelease
```

---

## Step 5: Publish & Pass Google OAuth Verification

1. Enable **GitHub Pages** (`Settings -> Pages -> Deploy from a branch: main /docs`) so your Homepage + `privacy.html` are live.
2. While in **Testing** mode: add up to 100 test emails under **Audience -> Test users**.
3. Click **Publish App -> In Production** and submit **OAuth App Verification** in Google Cloud Console:
   - Record a short 1-minute screencast showing a user tapping **Log in with Google**, browsing their audio/ebook folders in Drive, and streaming in RAM.
   - Explain clearly that no user files, emails, or tokens are ever stored on any developer server (the Cloudflare Worker is strictly a stateless OAuth secret wrapper forwarding requests directly to `oauth2.googleapis.com/token`).
4. Once approved by Google Trust & Safety, **anyone** who installs `gdrivestream.koplugin` on Kindle and `GDriveStream-Audio.apk` on Android can tap **Log in with Google -> Scan Kindle QR** immediately with zero setup!
