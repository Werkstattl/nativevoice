# PocketAloud for Android

Listen to articles, notes and e-books without sending the text to a server. PocketAloud runs on your Android device, even in airplane mode. All **30 voices in 8 languages** are included. No ads or account required.

**NativeVoice is now PocketAloud.** The screenshots below show the previous name. If Google Play or your Android menus still say **NativeVoice**, it's the same app.

[**Get PocketAloud on Google Play**](https://play.google.com/store/apps/details?id=com.werkstattl.englisay2) · [User guide](docs/USAGE.md) · [Build from source](docs/BUILDING.md) · [Report a problem](https://github.com/Werkstattl/pocketaloud/issues)

<p>
  <img src="docs/images/reading.png" width="31%" alt="PocketAloud reading a passage offline, with playback and skip controls">
  <img src="docs/images/setup.png" width="31%" alt="Voice and speed options with a shortcut to Android text-to-speech settings">
  <img src="docs/images/voices.png" width="31%" alt="Choosing among the four US English voices">
</p>

## Try it

- **Read a passage.** Select text in your browser and choose **Share → PocketAloud**. Send the passage itself, not just the URL. Sharing a passage replaces the current draft.
- **Listen in an e-book reader (beta).** Open PocketAloud once and accept the terms. Under **Voice & options → Use in other apps (beta)**, choose PocketAloud as the preferred Android text-to-speech engine. Start reading aloud in a compatible reader. The reader supplies the text and controls playback. PocketAloud does not import EPUBs or add reader text to its history.
- **Choose a voice.** Use automatic language detection or pick a language and voice. Adjust the speed from 0.5× to 2.5×, even during playback. You can listen with the screen locked.

English (US), German, Spanish, French, Italian, Brazilian Portuguese, Russian and Hindi are supported. See the [complete voice list](docs/USAGE.md#voices).

Reading and listening are free. The Google Play version offers **Premium** for saving and sharing WAV files from the app. Speech generation works without Google Play. Purchases and in-app review requests use Google's services.

## Privacy

Speech synthesis and language detection happen on the device. PocketAloud saves the editor draft locally. Depending on your device settings, Android may include the draft and preferences in system backups or device transfers. PocketAloud stores history and favorites in Android's no-backup directory. Clearing history does not erase the draft or favorites. Sharing a WAV file gives the receiving app access to the audio.

[Privacy policy](https://werkstattl.com/legal/nativevoice-privacy/) · [Terms of use](https://werkstattl.com/legal/nativevoice-terms-of-use/) · [Report a security issue privately](SECURITY.md)

## Build and test

Use JDK 21, Android SDK Platform 37.0 and Build-Tools 37.0.0. Set `ANDROID_HOME` or set `sdk.dir` in `local.properties`. No release credentials are needed.

```sh
git clone https://github.com/Werkstattl/pocketaloud.git
cd pocketaloud
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The first build downloads and verifies [pinned speech assets](gradle/speech-assets.gradle.kts). The resulting APK includes the models and voices, so there is no model download on first launch. Use an ARM device running Android 8.0 or later. A debug APK cannot replace a Play installation signed with a different key.

- [Build instructions, device tests and native filter rebuild](docs/BUILDING.md)
- [How the speech pipeline works](docs/SPEECH.md) — KittenTTS 2 Pico INT4, ONNX Runtime and eSpeak NG

## License

PocketAloud's application code is licensed under the [GNU Affero General Public License, version 3 only](LICENSE) (`AGPL-3.0-only`). The [section 7 permission](app/src/main/assets/licenses/NativeVoice.txt) allows linking and distributing the app with Google Play Billing and In-App Review, including the Google dependencies required for those two integrations. It does not waive the source code obligations for PocketAloud itself.

The speech models, voices, standalone pronunciation tool and other [third-party components](THIRD_PARTY_NOTICES.md) retain their own licenses.

## Feedback

For playback or pronunciation problems, include your Android version, device model, app version, language, voice and speed. For reader issues, include the reader's name and version. Use a short invented passage instead of sharing private text or a book excerpt.
