# DialerPatch

Xposed module for Phone by Google (`com.google.android.dialer`). It enables Audio Emoji when a server-side flag has turned them off, lets you replace the Audio Emoji sounds with your own, and can unlock built-in call recording.

## Features

- **Soundpad** with batch import, categories, favorites, search, manual ordering and multi-selection. Preview tracks locally or send them during a call.
- **UwUpad** with search, language filters, tags, local preview and import into a soundpad category. A personal API key is optional for local use and required for the online catalog.
- **Waveform editor** with zoom, adjustable start and end points, selection playback and export as a copy or replacement.
- **Audio Emoji preview** with pause, resume and seeking on this phone.
- **Backup and restore** for sounds, library organization and preferences. ZIP backups are unencrypted. Store them privately and make a fresh backup before replacing your library.
- **Diagnostics** for root access, hook registration, the method cache and communication with Phone by Google.

- **Enable Audio Emoji** when they are disabled by a server-side flag.
- **Custom sounds**: replace any of the six Audio Emoji sounds with your own file from a settings screen in the module app.
- **No button lock**: the Audio Emoji buttons are blocked only while the on-screen animation plays, not for an extra second after the sound.
- **Call recording** on supported configurations. Announcement behavior depends on your device and Phone build.
- **Pixel builds on other phones**: `-pixel2026` Dialer builds no longer say "This device is not supported", and Audio Emoji reach the other person (see below).

## How it works

The Dialer is obfuscated and class names change between versions, so the module finds the classes it needs at runtime with [DexKit](https://github.com/LuckyPray/DexKit) by searching for stable strings. The module caches the results for subsequent launches. Check Diagnostics for individual hook status after an update.

Audio Emoji sounds are sent in the caller's voice stream, so the other person hears them and does not need the module.

## Requirements

- Root
- Zygisk or [ReZygisk](https://github.com/PerformanC/ReZygisk)
- LSPosed or fork [Vector](https://github.com/JingMatrix/Vector)
- Phone by Google (`com.google.android.dialer`)

## Installation

1. Install the APK.
2. Grant root permissions
3. Enable the module in Vector (or LSPosed).
4. Set the scope to `com.google.android.dialer` and System Framework (`android`), then reboot.
5. Force-stop Phone by Google and open it again.
6. Check Settings in the Phone app.

### Updating

Install the new APK over the old one and force-stop Phone by Google. Releases are signed with a permanent key, so updates install without uninstalling. v1.0 was signed with a different key: if you have v1.0, uninstall it once before installing a newer version.

## Pixel builds and non-Pixel phones

Newer `-downloadable` Dialer builds (242+) no longer contain Audio Emoji. Use a `-pixel2026` build instead; the module reports the Pixel 2026 system feature to the Dialer so it stops showing "This device is not supported".

Audio Emoji are sent to the other person through the Telephony Tx audio device, which audioserver allows only for apps holding `MODIFY_PHONE_STATE`. On Pixel the Dialer is a privileged system app; on other phones it is not, so the sound plays only locally. The same applies to call recording, which reads the call audio and needs `CAPTURE_AUDIO_OUTPUT`; without it recording saves nothing. To fix both, the module hooks `system_server` and reports these two permissions to audioserver for the Dialer only. Enable **System Framework** in the module scope and reboot for this to work.

Before recording starts, the Dialer plays a disclosure. Apart from a few countries with a built-in file, it synthesizes the disclosure with the default TTS engine. If that engine has no voice for the language (for example, the OnePlus engine has no Russian), the Dialer would cancel the recording. In that case the module writes a short silent file instead, for any language.

## Custom sounds

Open the DialerPatch app. There is one block for each emoji with Choose, Play and Reset buttons. The language button switches between English and Russian.

- Any file the Dialer can play works: tested with Ogg and MP3 (including 44.1 kHz stereo). Any length, nothing is trimmed.
- The other person hears your sound too.
- The app copies the file into the Dialer's private storage using root commands, so it asks for root access. After you reinstall the app with a different signature, grant root again and restart the app.
- Reset removes your file and the original sound is used again.

## Soundpad and backup

The row play button previews a sound on this phone. During a call, tap the row to send the sound. Long-press a row to select sounds. Select one to open the waveform editor. Use **Save a copy** to keep both versions. The Audio Emoji interruption switch controls whether each new emoji stops the previous one. The local playback switch controls whether you also hear the soundpad track you send.

After updating the module, restart Phone by Google before testing the soundpad. Playback commands are tied to the active call. Ending the call cancels pending playback.

End the call before restoring a ZIP. Restore replaces the library and settings. Save a separate backup of the destination device first. Keep free space for the archive, unpacked sounds and a second copy for Phone by Google. The archive has checksums to detect corruption. Only import backups you trust.

If rollback is pending, keep the app installed, keep its data and the original ZIP, check storage and root access, then reopen DialerPatch. **Retry** resumes rollback. If it still fails, copy the report from **Diagnostics**. The restore stage and error code help identify the failing operation without sending file names. A working root check alone cannot confirm that file replacement succeeded.

If Android cannot confirm a settings write during restore, DialerPatch saves the settings in a private local file. It updates that file as you edit your preferences and loads it before choosing the language and theme. Diagnostics shows when local storage is active. If saving fails, check free space and export a ZIP before closing the app.

### Optional UwUpad catalog

Create a personal key in your [0pad account settings](https://v0.uwupad.me/) under **Developer API**. In DialerPatch, enter it under **Settings → UwUpad API key**, then open the **UwUpad** tab. The key is encrypted on this device and excluded from backups. Removing it in DialerPatch only removes the local copy.

Search or leave the field empty to browse popular or recent sounds across all categories. Select one or more languages or reset to **All languages**. Tap folded tags to expand them. The API feed can differ from the website. Preview plays locally and uses the [UwUpad download API](https://github.com/UwUpad/v0-docs). Choose **Add** and a category to keep a WAV in your soundpad. The catalog limits preview and import to 120 seconds, 12 MiB per download and 32 MiB of decoded PCM. These limits apply only to UwUpad. Only use effects you have permission to use.

## Call recording

The module can unlock the Dialer's built-in call recording in countries where it is disabled. Recording and announcement behavior can vary with the Phone build, firmware and language. Hook registration alone does not confirm the behavior of a live call.

Recording laws differ between countries, and many require the consent of the other person. You are responsible for how you use this feature.

## Tested on

| Dialer version | ROM | Android |
|---|---|---|
| 250.0.1037633866-pixel | Redmi 9, LineageOS | 17 |
| 251.0.1043207106-publicbeta | OxygenOS 16, OnePlus 13 | 16 |
| 241.0.991235506-publicbeta | OxygenOS 16 | 16 |
| 240.0.986973448-pixel | PixelOS | 13 |

If the Dialer updates and a hook stops working, the module searches for the classes again on the next launch.

## Troubleshooting

Open **Settings → Diagnostics** to check root access, connection status, method cache and hook registration. The table above lists tested configurations. A static check of another build does not verify playback on a device.

Check the log:

```sh
su -c "logcat -d | grep -E 'DialerPatch|SonicHook|NoLockHook|RecordingHook'"
```

Log of the module app (custom sounds screen):

```sh
su -c "logcat -d -s DialerPatchApp"
```

If nothing shows up, make sure the module is enabled, the scope includes `com.google.android.dialer`, and you force-stopped the Dialer after enabling it.

## Building

Use JDK 17, Gradle 8.4 and Android SDK 34.

```sh
bash tests/smoke.sh
gradle assembleDebug
```

The APK ends up in `app/build/outputs/apk/debug/`. GitHub Actions builds a signed release APK when signing secrets are configured. Without them, it produces a debug APK. Debug and published APKs use different signing keys.

## Disclaimer

This module is experimental and provided as is, without warranty of any kind. It changes the behavior of a third-party app, so use it at your own risk. The author is not responsible for any damage, data loss, or account restrictions that may result from using it. Not affiliated with or endorsed by Google.
