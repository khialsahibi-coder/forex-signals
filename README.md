# Forex Signals (Android)

Live forex chart with BUY / SELL / HOLD signals. No API key needed.
Data comes from Yahoo Finance's public chart endpoint (unofficial, may change or rate-limit).

## Get the app from GitHub (no Android Studio needed)
1. Create a new GitHub repo and upload all files in this folder (keep the `.github` folder).
2. Open the repo's **Actions** tab, then run **Build APK** (it also runs on every push to `main`).
3. When it finishes, open the run and download the **ForexSignals-debug-apk** artifact.
4. Unzip it, copy `app-debug.apk` to your phone and install it (allow "install unknown apps").

## Or build in Android Studio
`git clone <your-repo-url>` then File > Open the folder and press Run.

## Signal logic
- SMA(9) > SMA(21) and RSI(14) < 70: BUY
- SMA(9) < SMA(21) and RSI(14) > 30: SELL
- Otherwise: HOLD

Educational use only. Not financial advice.
