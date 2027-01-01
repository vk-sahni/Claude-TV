# Couchside

Chat with Claude on an Android TV or Google TV, using the remote. The same APK also runs on
Android phones and tablets, with a one-column layout.

Couchside is an independent, unofficial app. It isn't made or endorsed by Anthropic.

- Ask by voice, with the on-screen keyboard, or from a starter question
- Answers stream in large text, scroll with the up and down keys, and can be read aloud
- Web search with sources (can be turned off)
- Chats are saved on the TV

## What you need

- A TV or box running Android 8.0 or later. Samsung (Tizen), LG (webOS) and Roku TVs can't run it.
- An API key from [Claude Console](https://platform.claude.com/settings/keys) with credit on the account.
  API use is billed there. A claude.ai subscription (Pro or Max) doesn't cover it.

## Install

On the TV, turn on **Developer options** (Settings > System > About, then press OK on *Android TV OS build* seven times).

**From a computer:** turn on *USB debugging* or *Wireless debugging* in Developer options, then:

```
adb connect <TV address>:5555
adb install -r couchside.apk
```

Newer TVs show a different port, and ask you to run `adb pair` first.

**Without a computer:** copy the APK to a USB stick, or send it from your phone with an app such as
*Send files to TV*. Open it in a file manager on the TV and allow installs from that app when asked.

Then open Couchside, choose **Connect API key**, and scan the QR code with a phone on the same Wi-Fi.

### On a phone

Open the APK on the phone and allow installs from that app when asked. Then tap **Connect API key**, then **Add API key**,
and paste your key. Hold a chat to delete it, or an answer to copy it.

## Two versions

- **Own key** (the default build): each person connects their own API key. This README describes that version.
- **Sign-in:** people sign in with their email and use a Couchside server that you run, with a free trial and limits.
  The same server also gives you a web app for iPhone, Android, Windows, Mac and Linux.
  It uses one model chosen by the server and has no web search. See [server/README.md](server/README.md).

## Remote control

| Key | Does |
|---|---|
| Up / Down in a chat | Scroll. Down at the end moves to the question box |
| Left | Chat list and settings |
| OK, held, on a saved chat | Delete it |
| Back while answering | Stop |
| Play/Pause | Read the last answer aloud, or stop |

The **Speak** button appears only if the TV has a speech recogniser. Most keyboards also have a microphone key.

## Privacy

In the sign-in version, questions pass through the Couchside server on their way to Anthropic and aren't stored there.
In the own-key version:

Questions go from the TV to Anthropic's API and nowhere else. The API key is encrypted with a key held in the
Android Keystore. When you send it from your phone it is masked with a one-time code from the QR code, so it
doesn't cross your Wi-Fi in readable form. Voice input is handled by the TV's own speech service.

## Sync with claude.ai

There isn't any. Anthropic has no public way for other apps to read personal claude.ai chats, so chats on the TV
and chats in the Claude app stay separate.

## Build

Needs JDK 21 and the Android SDK (platform 36).

```
./gradlew assembleRelease      # app/build/outputs/apk/release/app-release.apk
./gradlew testDebugUnitTest    # also saves screenshots to app/build/screens
```

Without a `keystore.properties` file (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) the APK is signed
with the debug key of the computer that built it. Android refuses to update an app with one signed by a different key,
so use your own keystore if you plan to release updates.
