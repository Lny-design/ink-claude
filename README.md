# Ink Claude

claude.ai for the Mudita Kompakt, with no Google needed. Package `au.lny.inkclaude`.

## What it does
- Loads claude.ai inside the app, signed in with your email (the official app's login needs Google)
- Black and white with no animations. Buttons: ←, New (new chat), Speak, Update
- **Speak**: uses an offline speech app if one is installed (e.g. Marmalade STT from F-Droid) and types
  what you said into the message box. Without one, it presses claude.ai's own mic button
- Microphone is only allowed for claude.ai, and only while the app is open
- Attach photos and files to chats
- Claude's sign-in email links can open straight in the app
- Closes completely when you leave it, so nothing runs in the background.
  The exception is mid-login, so you can switch to your email for the code

## Build
Every push to `main` builds the APK with GitHub Actions ("Build APK"). Download the
**Ink-Claude-x.x** artifact (a zip holding one APK), unzip it and sideload it.

The signing key (`app/ink-claude.keystore`) is committed on purpose, so new builds install over
old ones and keep your login. Keep this repo private.
