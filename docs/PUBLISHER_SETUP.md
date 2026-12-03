# Publisher One-Time Setup Guide (Zero-Config APK & Plugin)

Follow these steps **once** as the app publisher so **any end user** can install `gdrivestream.koplugin` + `GDriveStream-Audio.apk` and simply tap **Log in with Google -> Scan Kindle QR**, without creating a Google Cloud Project.

---

## Step 1: Turn On Your App Homepage & Privacy Policy (GitHub Pages)

1. Open your repository on GitHub (`vyasvihaanv-cyber/gdrivestream.koplugin`).
2. Go to **Settings -> Pages**.
3. Under **Build and deployment -> Source**, select **Deploy from a branch**.
4. Under **Branch**, select **`main`** and folder **`/docs`**, then click **Save**.
5. Wait ~1 minute. Your live URLs are:
   - **Homepage:** `https://vyasvihaanv-cyber.github.io/gdrivestream.koplugin/`
   - **Privacy Policy:** `https://vyasvihaanv-cyber.github.io/gdrivestream.koplugin/privacy.html`

---

## Step 2: Create Your Permanent Release Keystore

A stable signing keystore ensures every APK update has the exact same **SHA-1** fingerprint so Google Play Services keeps recognizing your app.

### Option A — Android Studio (No Terminal Needed)
1. Open `android/` in Android Studio.
2. Click **Build -> Generate Signed App Bundle / APK -> APK -> Next -> Create new...**.
3. Save `gdrivestream-release.jks` safely on your computer (with alias `gdrivestream` and your chosen password).

### Option B — Command Line (Windows PowerShell, Mac, or Linux)
If `keytool` is not installed yet, install Java 17 and open a **new** terminal window:
- **Windows:** `winget install EclipseAdoptium.Temurin.17.JDK`
- **Mac:** `brew install openjdk@17`
- **Ubuntu/Debian:** `sudo apt install openjdk-17-jdk`

Then run:
```bash
keytool -genkeypair -v -keystore gdrivestream-release.jks -alias gdrivestream -keyalg RSA -keysize 2048 -validity 10000
```

Print the **SHA-1** fingerprint (for Google Cloud Console in Step 3):
```bash
keytool -list -v -keystore gdrivestream-release.jks -alias gdrivestream
```
Copy the line starting with `SHA1:` (`AA:BB:CC:...`).

Encode the `.jks` file to Base64 for GitHub Actions (Step 5):
- **Windows PowerShell:**
  ```powershell
  [Convert]::ToBase64String([IO.File]::ReadAllBytes("gdrivestream-release.jks")) | Set-Clipboard
  ```
- **Mac:** `base64 -i gdrivestream-release.jks | pbcopy`
- **Linux:** `base64 -w0 gdrivestream-release.jks`

*(Keep `gdrivestream-release.jks` private — never commit `.jks` files to GitHub.)*

---

## Step 3: Create ONE Google Cloud Project & OAuth Clients

1. Go to [Google Cloud Console](https://console.cloud.google.com/) and create a project (e.g., `GDriveStream`).
2. Search for **Google Drive API** -> click **Enable**.
3. Go to **Google Auth platform** (or **APIs & Services -> OAuth consent screen**) -> **Get started**:
   - **App name:** `GDriveStream Audio`
   - **User support email:** your email
   - **Audience:** **External**
   - **Contact information:** your email -> **Create**.
   - **Branding:**
     - **Application home page:** `https://vyasvihaanv-cyber.github.io/gdrivestream.koplugin/`
     - **Privacy policy link:** `https://vyasvihaanv-cyber.github.io/gdrivestream.koplugin/privacy.html`
     - **Authorized domains:** `vyasvihaanv-cyber.github.io` -> **Save**.
   - **Data Access -> Add or remove scopes** -> select **both**:
     - `https://www.googleapis.com/auth/drive.readonly`
     - `https://www.googleapis.com/auth/drive.appdata`
     -> **Update -> Save**.
   - **Audience -> Test users:** add your Gmail address for initial testing.
4. Go to **Clients -> Create client** and create **two clients** in the **same** project:
   - **Client 1 (Android):**
     - Application type: **Android**
     - Package name: `com.gdrivestream.audio`
     - SHA-1 certificate fingerprint: paste `SHA1:` from Step 2 -> **Create**.
   - **Client 2 (Web application):**
     - Application type: **Web application**
     - Name: `GDriveStream Token Broker`
     - Leave redirect URIs blank -> **Create**.
     - Copy both the **Client ID** and **Client Secret**.

---

## Step 4: Deploy the Stateless OAuth Broker in Cloudflare (Browser Only)

This tiny free Cloudflare Worker attaches `WEB_CLIENT_SECRET` in memory so confidential secrets are never shipped inside the Android APK or Kindle plugin.

1. Log in to [dash.cloudflare.com](https://dash.cloudflare.com/).
2. Go to **Compute (Workers) -> Workers & Pages -> Create -> Start with Hello World!**.
3. Name it `gdrivestream-oauth` and click **Deploy**.
4. Click **Edit code**, select all existing code, delete it, paste the entire contents of [`tools/cloudflare-oauth-worker/worker.js`](../tools/cloudflare-oauth-worker/worker.js), and click **Deploy**.
5. Open the Worker's **Settings -> Variables and Secrets** and click **+ Add** twice:
   - Type = **Secret**, Name = `WEB_CLIENT_ID`, Value = *(Web Client ID from Step 3)* -> **Deploy**
   - Type = **Secret**, Name = `WEB_CLIENT_SECRET`, Value = *(Web Client Secret from Step 3)* -> **Deploy**
6. Copy the Worker URL from **Domains & Routes** (for example `https://gdrivestream-oauth.<subdomain>.workers.dev`).

---

## Step 5: Configure GitHub Actions & Build Your Public APK

In your GitHub repository go to **Settings -> Secrets and variables -> Actions**:

### Variables (`Variables` tab -> New repository variable)
- `GDS_WEB_CLIENT_ID` = *(Web Client ID from Step 3)*
- `GDS_TOKEN_PROXY_URL` = *(Cloudflare Worker URL from Step 4)*
- `GDS_DROPBOX_APP_KEY` = *(Optional — Dropbox App Key with `http://127.0.0.1` redirect URI for 1-tap Dropbox login)*
- `GDS_ONEDRIVE_CLIENT_ID` = *(Optional — Microsoft Entra Application (client) ID with Mobile & desktop `http://127.0.0.1` redirect URI for 1-tap OneDrive login)*

### Secrets (`Secrets` tab -> New repository secret)
- `GDS_KEYSTORE_BASE64` = *(Base64 text from Step 2)*
- `GDS_KEYSTORE_PASS` = *(keystore password)*
- `GDS_KEY_ALIAS` = `gdrivestream`
- `GDS_KEY_PASS` = *(key password)*

Open the **Actions** tab -> **Build Android APK** -> **Run workflow** (or push a version tag like `v1.10.0`). Every `v*` tag push or published release automatically attaches **`GDriveStream-Audio.apk`** (alongside `gdrivestream.koplugin.zip`) directly as a GitHub Release Asset!

---

## Step 6: Test & Verify With Google

1. **Test on your devices:** Install `gdrivestream.koplugin.zip` and `GDriveStream-Audio.apk` from your latest GitHub Release, tap **Log in with Google**, then scan the Kindle's **Show Setup QR** (`Tools -> Google Drive Stream -> Link via Phone App or Browser`).
2. **Open to everyone:** Record a ~1-minute unlisted YouTube demo showing **Log in with Google** and Drive streaming, click **Publish app** under **Audience** in Google Cloud Console, and submit **OAuth App Verification** (noting no Drive files or tokens are stored on any developer server).
