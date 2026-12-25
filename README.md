# Dhruv

A personal, owner-only AI assistant for Android. Speak or type; Dhruv answers and acts on the phone: reminders, calls,
messages, weather, web search and more. It runs on free services (Gemini free tier, Open-Meteo, keyless web search).

## How it works

```
Android app  ── signed requests ──>  Dhruv proxy (your PC)  ──>  Gemini
```

- **`app/`**: Kotlin and Jetpack Compose. Runs the assistant loop, every tool, the reminders and the voice check on the phone.
- **`proxy/`**: a small Spring Boot server. It holds the Gemini API key, forwards requests and does web searches.
- **`server/`**: holds the secrets file (`.env`) and the phone registry the proxy uses. The Python code in it is the older
  server from before the assistant; the app no longer needs it.

Reminders live on the phone and ring without the server or the internet. Asking Dhruv something needs the server running.

## What it can do

| Area | Tools |
|---|---|
| Reminders | create, list, complete, delete; repeats, snooze, re-ring, time zones and daylight saving |
| Contact | call, SMS, WhatsApp message, current location as a map link, WhatsApp live location |
| Phone | alarms, timers, open apps, directions, play media, flashlight, volume, settings pages, battery status |
| Information | weather, web search, calendar |
| Memory | remember, recall and forget facts |

## Security

- The Gemini key stays on the server and is never in the app.
- Each phone signs its requests with a key in the Android Keystore, unlocked by fingerprint. New phones can register only
  over USB, not through the public address.
- Voice match is a convenience, not security. Deleting always needs a fingerprint; calls and SMS need a tap.
- WhatsApp messages and live location are only sent when you press Send in WhatsApp.
- On Gemini's free tier, Google may use what you send to improve its products.

## Set up

You need Windows, [Android Studio](https://developer.android.com/studio) (its bundled Java 21 is used), a phone with
Android 9 or newer and a strong fingerprint sensor, and `cloudflared` (`winget install Cloudflare.cloudflared`).

1. **Secrets.** Copy `server/.env.example` to `server/.env`. Fill in `GEMINI_API_KEY` (free, from
   [Google AI Studio](https://aistudio.google.com/apikey)) and `DHRUV_TOKEN` (any random text of 24 characters or more).
   Never commit this file.
2. **App.** With the phone connected and USB debugging on:
   ```powershell
   $env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr"
   .\gradlew :app:installDebug
   ```
3. **Server.** This builds it on the first run, starts it, and opens a public Cloudflare address:
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\start-public.ps1
   ```
4. **Register the phone once, over USB.** Run `adb reverse tcp:8787 tcp:8787`. In Dhruv, open Settings → Assistant server, use
   `http://127.0.0.1:8787` and your `DHRUV_TOKEN`, and tap **Save & test**.
5. **Use it anywhere.** Replace the address with the public one the script printed. With USB connected, the script offers it to
   the phone for you.
6. In Settings, enroll your voice and fix anything marked under **Alarm health**.

## Limits

- The PC must be on and the script's window open for Dhruv to answer. The free Cloudflare address changes at every start.
- WhatsApp live location needs the "Dhruv live location" accessibility service, WhatsApp in English, and can break when
  WhatsApp changes its screens.
- The app is built for one owner: the name, default city and home time zone are set in the source.

## Tests

```powershell
.\gradlew :app:testDebugUnitTest :app:lintDebug
.\gradlew -p proxy test
```

To run the app on an x86_64 emulator, add `-PemulatorAbi` to the build command.

## Third-party parts

- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0) in `app/libs`, and the speaker model described in
  `app/src/main/assets/speaker/NOTICE.txt`
- Inter and Space Grotesk fonts (SIL Open Font License, texts in `app/src/main/assets/licenses`)
