# Changelog

## [v1.2.0] - 2026-12-09
- **Android Accessibility AI Input & UI Automation Engine:** Added `PulseAccessibilityService`, `UiInspector` (structured JSON hierarchy + password masking), `UiAutomationEngine` (`ACTION_CLICK`, `ACTION_SET_TEXT`, `ACTION_PASTE` fallback, `ACTION_SCROLL_FORWARD/BACKWARD`, `GestureDescription` tap/long-press/swipe, switch toggle verification), and `ScreenStateMonitor` (lock/screen-off safety guard).
- **AI Natural-Language Command Planner & Safe Workflow Executor:** Added deterministic offline planner + optional encrypted Gemini API planner (`SecureVault`), sequential one-step execution with state verification, loop cap, timeouts, sensitive-action confirmation dialogs, and Emergency Stop.
- **Settings & Hardware Panel Automation:** Added Wi-Fi, Hotspot, Bluetooth, Mobile Network, and Brightness workflows respecting Android 10–16 restrictions with real state verification.
- **Wake-Phrase Voice Mode & AI Lab Testing UI:** Added `WakeWordSession` (`"hey pulse"`) + `AI Lab` debugging screen with all 10 testing controls, hierarchy JSON inspector, saved form profile, and live execution log.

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
