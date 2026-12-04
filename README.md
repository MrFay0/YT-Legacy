# TabTube — Lightweight YouTube Client for Samsung Galaxy Tab 2 (Android 4.1.2 / API 16)

TabTube is a zero-dependency, pure-Java YouTube client built specifically for legacy Android 4.1.2 (API 16, 1 GB RAM) hardware such as the Samsung Galaxy Tab 2 (OMAP4430). It pairs a lightweight Python FastAPI + `yt-dlp` proxy backend with an automated GitHub Actions release pipeline and a 1-click in-app auto-updater.

## Repository Layout

- `/backend` — Python FastAPI + `yt-dlp` + `httpx` proxy server (search, H.264/AAC progressive MP4 stream with HTTP `Range` seeking, and thumbnail proxy).
- `/android-app` — Pure Java Android project (`minSdkVersion 16`, `targetSdkVersion 23`, `compileSdkVersion 30`, AGP `7.4.2`, zero external libraries, < 1 MB APK).
- `/.github/workflows/release.yml` — Automatically builds, signs, and publishes `TabTube-v1.0.<run_number>.apk` to GitHub Releases on every push to `main`.

---

## 1. Deploy `/backend` for Free

Pick any one of these free container hosts:

### Option A: Render (Free Web Service)
1. Push this repository to GitHub.
2. Go to [render.com](https://render.com) -> **New +** -> **Web Service** -> connect your repository.
3. Set **Root Directory** to `backend` and **Runtime** to **Docker**.
4. Choose the **Free** plan and click **Create Web Service**.
5. Copy your live URL (for example `https://tabtube-backend.onrender.com`).

### Option B: Koyeb (Free Nano Instance)
1. Go to [koyeb.com](https://www.koyeb.com) -> **Create Service** -> **GitHub**.
2. Select your repository, set **Work directory** to `backend`, and choose **Dockerfile** builder.
3. Expose port `7860` (or rely on Koyeb's injected `PORT`) and deploy.

### Option C: Hugging Face Spaces (Free Docker Space)
1. Go to [huggingface.co/spaces](https://huggingface.co/spaces) -> **Create new Space**.
2. Choose **Docker** -> **Blank** -> **Free CPU basic**.
3. Upload `backend/Dockerfile`, `backend/requirements.txt`, and `backend/main.py` to the Space root.
4. The Dockerfile already defaults to port `7860`, matching Hugging Face Spaces automatically.

---

## 2. Generate `KEYSTORE_BASE64` Once (No PC Required)

Android requires every update APK to be signed with the **same release keystore**; otherwise the installer refuses to upgrade the app in place. Generate your keystore **once** using either a browser or Termux on your phone/tablet:

### Option A: From a Browser (GitHub Codespaces — Free)
1. Open your GitHub repository in a browser -> click **Code** -> **Codespaces** -> **Create codespace on main**.
2. In the terminal at the bottom, run:

```bash
keytool -genkeypair -v \
  -keystore release.jks \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -alias tabtube \
  -storepass ChangeMeStorePass123 \
  -keypass ChangeMeKeyPass123 \
  -dname "CN=TabTube, OU=Mobile, O=TabTube, L=City, S=State, C=US"

base64 -w 0 release.jks
```

3. Copy the entire single-line Base64 output.
4. Delete the temporary file (`rm release.jks`) so you never accidentally commit it to git.

### Option B: From Android via Termux (No PC)
1. Install [Termux](https://f-droid.org/packages/com.termux/) on any Android phone.
2. Run:

```bash
pkg update -y && pkg install -y openjdk-17
keytool -genkeypair -v \
  -keystore release.jks \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -alias tabtube \
  -storepass ChangeMeStorePass123 \
  -keypass ChangeMeKeyPass123 \
  -dname "CN=TabTube, OU=Mobile, O=TabTube, L=City, S=State, C=US"

base64 -w 0 release.jks > keystore.b64
cat keystore.b64
```

3. Copy the contents of `keystore.b64` and keep a backup of `release.jks` safely offline.

---

## 3. Configure GitHub Secrets & App Constants

1. In your GitHub repository, go to **Settings -> Secrets and variables -> Actions -> New repository secret** and add all 4 secrets:
   - `KEYSTORE_BASE64` — the single-line Base64 string from Step 2
   - `KEYSTORE_PASSWORD` — the `-storepass` value (e.g., `ChangeMeStorePass123`)
   - `KEY_ALIAS` — the `-alias` value (e.g., `tabtube`)
   - `KEY_PASSWORD` — the `-keypass` value (e.g., `ChangeMeKeyPass123`)
2. Edit `android-app/app/src/main/java/com/tabtube/app/UpdateManager.java` and replace:
   - `GITHUB_OWNER = "YOUR_GITHUB_USERNAME"`
   - `GITHUB_REPO = "YOUR_REPO_NAME"`
3. *(Optional)* Edit `DEFAULT_BACKEND_URL` in `MainActivity.java` with your deployed backend URL (you can also change it anytime at runtime via the **Server** button inside the app).
4. Push to `main`. GitHub Actions will automatically build, sign, and publish `TabTube-v1.0.<run_number>.apk` under **Releases**.
5. Install the first APK once on your Galaxy Tab 2 (with **Settings -> Security -> Unknown sources** enabled). Every future push to `main` will automatically trigger the in-app **Update Available -> Update Now** dialog!
