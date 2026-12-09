# Changelog

## [v1.1.0] - 2026-12-09
- **Keep-Alive & Reliability Fixes:** Added Android 15/16 `specialUse` foreground keep-alive mode, automatic `requestRebind()` recovery on disconnect/resume/tile tap, and true live service binding status on Dashboard.
- **Gmail SMTP + IMAP PEEK Auto-Reply:** Added pure-Kotlin TLS IMAP `BODY.PEEK` multi-signal matcher (sender name + subject + timestamp) + threaded SMTP reply sender with automated/no-reply filtering and `Message-ID` deduplication.
- **Encrypted Credential Vault:** Added `AndroidKeyStore` AES-GCM encryption for local Gmail App Password storage plus a live **Test IMAP + SMTP Connection** dialog in Voice & Apps.
- **WearableExtender & Diagnostic Logging:** Inspects `WearableExtender` actions for `RemoteInput` and logs skipped/unmatched/diagnostic notes in Logs.

## [v1.0.0] - 2026-12-09
- Initial working release of **PulseReply**.
- Automated `NotificationListenerService` + `RemoteInput` replies for WhatsApp, WhatsApp Business, Instagram, Gmail, and Telegram.
- Priority-ordered rule engine (`Contains`, `Exact`, `Starts with`, `Regex / Wildcard`, `Welcome`, `Catch-All`) with contact/group filtering, cooldowns, echo/loop guard, and dynamic template variables.
- Quick Settings `TileService`, voice Speech-to-Text command & app launcher, Bluetooth Driving Mode, optional TTS readout, and built-in Rule Test Sandbox.
