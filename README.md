# PulseReply

Lightweight native Kotlin Android auto-responder and voice automation app using official Android APIs (`NotificationListenerService`, `RemoteInput`, `RecognizerIntent` Speech-to-Text, `TextToSpeech`, `PackageManager`, and Quick Settings `TileService`).

## Features
- **Supported Channels:** WhatsApp (`com.whatsapp`), WhatsApp Business (`com.whatsapp.w4b`), Instagram (`com.instagram.android`), Gmail (`com.google.android.gm`), and Telegram (`org.telegram.messenger`).
- **Rule Engine:** Priority-ordered matching (`Contains`, `Exact`, `Starts with`, `Regex / Wildcard *`, `Welcome` with reset window, and `Catch-All`), case sensitivity toggle, reply variants (`||` rotation/random), dynamic placeholders (`{name}`, `{chat}`, `{app}`, `{time}`, `{date}`, `{message}`), per-rule delay & cooldown.
- **Contact & Chat Filtering:** Direct chats only, Group chats only, or Both; Everyone, Saved Contacts, Unknown Leads, Whitelist, or Blacklist.
- **Echo & Loop Guard:** Prevents infinite self-reply loops when Android re-posts notifications after a reply.
- **Voice STT & App Launcher:** Launch installed apps by voice or 1-tap shortcuts, toggle responder hands-free, and dictate rule templates.
- **Smart Modes & Diagnostics:** Quick Settings tile, Bluetooth Driving Mode, optional TTS message readout, Quiet Hours, live Activity Logs, and built-in Rule Test Sandbox.

## Building via GitHub Actions
1. Install `git` in Termux (`pkg install git` — retry once your connection/mirror is fast, or run `termux-change-repo` first).
2. Initialize and push to GitHub:
   ```bash
   cd ~/storage/shared/Antigravity/phoneautoresponder
   git init -b main
   git add .
   git commit -m "Initial PulseReply Android app"
   git remote add origin https://github.com/<YOUR_USER>/<YOUR_REPO>.git
   git push -u origin main
   ```
3. Open your repository's **Actions** tab on GitHub, wait ~1–3 minutes for **Build Android APK**, and download the `PulseReply-debug-apk` artifact to install on your phone.
