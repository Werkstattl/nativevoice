# Reading with PocketAloud

On older versions, look for **NativeVoice** instead of **PocketAloud** in Android menus.

## Using the app

Type or paste text. **Voice & options → Auto-detect** is on by default. It identifies one language for the passage on your device, including on the first offline launch. Choose a language from the list or switch off **Auto-detect** to pin the language across launches and shares. Turn it back on to resume detection. Each language remembers your chosen voice.

For very short, ambiguous or unsupported text, the app keeps your last explicit language or voice choice. Before you make a choice it uses your device language if supported, otherwise English. Check the displayed language for mixed-language text.

Set the speed from 0.5× to 2.5× and tap **Generate Speech**. You can also adjust the speed while listening or paused. Release the slider to change tempo without generating the text again. With history enabled, this also updates the speed of the current history entry. After editing the text or speaker, the slider applies to the next reading. If Google Play is unavailable, you can still generate and play speech offline.

Once speech is ready, Premium users can **Save** a WAV to Downloads or **Share** it directly through the Android Sharesheet. Both actions export the whole recording at its playback speed when tapped (24 kHz mono, 16-bit PCM). On Android 8 and 9 (API 26–28), saving to Downloads may require a storage permission that PocketAloud doesn't request. Direct sharing needs no storage permission because it uses a temporary file in the app cache, not Downloads. Android grants the selected recipient temporary read access to that file. The recipient may keep its own copy. PocketAloud removes cached shares older than a day when starting a new reading session or preparing another share. Android may reclaim cache space sooner.

To listen from a browser or another Android app, select a passage and choose **Share → PocketAloud**. The shared text replaces the current draft. PocketAloud reads it aloud using the detected or pinned language, your preferred voice for that language and your last speed. Sharing another passage interrupts the previous one. On first launch, playback waits until you accept the terms. Share the selected text itself, as PocketAloud does not fetch the contents of web links.

## Voices

| Language | Voices in default order |
| --- | --- |
| Deutsch | Anna, Mia, Lukas, Paul |
| English (US) | Eleanor, Edith, Otis, Frank |
| Español | Sofia, Elena, Pablo, Mateo |
| Français | Amelie, Lea, Theo, Baptiste |
| Italiano | Francesca, Alessandro, Giorgio, Davide |
| Português (Brasil) | Juliana, Larissa, Gustavo, Caio |
| Русский | Olga, Tatiana, Sergei, Alexei |
| हिन्दी | Priya, Arjun |

An unconfigured language uses its first speaker. Upgrades keep the saved text, speed and any supported language as the fallback. Pico supports 8 of the previous 31 languages. If the saved language is unavailable, the fallback is English. Old voice IDs fall back to the first voice in the current language. Pico has no denoising-step or seed input.

## Use PocketAloud in a reader (free beta)

1. Open PocketAloud once and accept the terms before using speech in another app.
2. Expand **Voice & options → Use in other apps (beta)**. In Android's text-to-speech settings choose **PocketAloud** as the preferred engine. If the shortcut is unavailable, search Settings for “Text-to-speech”. You can switch back there at any time.
3. In a reader that supports Android TTS, select a supported book language and start reading aloud. Some readers let you select an engine and speaker directly, without changing your device default. A language-only selection uses the speaker saved for that language in PocketAloud. Reselect the language if the reader cached a previous choice.

The reader supplies each passage and controls playback, queueing and speed (limited here to 0.5×–2.5×). The app's speed slider and language detection are separate. The engine reports section ranges for highlighting, not individual word timings. Pitch adjustment isn't supported. Reader support and uninterrupted playback at high speeds depend on the app and device. This is not an EPUB importer.

The [system engine](../app/src/main/java/com/werkstattl/nativevoice/system/NativeVoiceService.kt) generates audio locally without adding reader text to drafts, history, favorites or review counts. It does not open a player or write a recording. Android TTS clients can request and save the audio themselves, even without being the default reader. PocketAloud's in-app **Save** and **Share** remain Premium features.

## Playback and local history

- Start a reading and switch apps or lock the screen. The media controls let you pause, resume, stop or skip 15 seconds in either direction. On a headset, previous and next also skip 15 seconds. The lock screen shows the voice and language and keeps the text private.
- Select text in the browser and choose **Share → PocketAloud**. Apps that support Android selection actions also offer **Read with PocketAloud**. A link on its own opens instructions and leaves your draft and playback intact. PocketAloud never downloads the page.
- Open the history icon at the top to find the last 30 distinct texts prepared successfully. Tap the star on any draft or entry to keep it. **Read again** uses the saved language, voice and speed for that reading. **Open text** loads it into the editor. Both features are free.
- The interface and first example follow the Android language in German, English, Spanish, French, Italian, Brazilian Portuguese, Russian and Hindi. On Android 13 and later you can also set PocketAloud's language in Android's app settings. The voice selector still controls speech independently. The bundle includes all translations for offline use.

History is on by default. Switch off **Save reading history** to stop adding entries. Clear past readings separately with **Clear history**. This preserves favorites. Removing a star keeps the text if it is still in history. The [private database](../app/src/main/java/com/werkstattl/nativevoice/preferences/ReadingLibrary.kt) stores texts and voice settings in Android's no-backup directory. It stores no recordings. The existing editor draft is separate and saves up to 20,000 characters in app preferences. Clear the editor separately to remove that draft.

The [media playback service](../app/src/main/java/com/werkstattl/nativevoice/audio/SpeechPlaybackService.kt) uses Android's MediaSession and speech audio focus. A transient focus interruption can resume automatically. Permanent focus loss, a manual pause or disconnecting headphones leaves playback paused. The foreground service ends on completion, stop, cancellation, task removal or after ten minutes paused once preparation has finished. The CPU wake lock is limited to speech preparation. The app does not need phone or microphone access.

PocketAloud starts reading a long passage as soon as its first section is ready. Generation and playback stay on the device. The progress bar shows how many sections are ready. The player shows how much audio you can already play or seek through.

**Pause** keeps your place while the rest of the text is prepared. **Cancel** or **Stop** during preparation discards the unfinished recording and keeps the text. Once preparation finishes, **Stop** rewinds the recording and Premium users can save the full WAV. Sharing a new passage replaces the previous reading.

Use **About PocketAloud** to check the installed version and open the [Terms of Use](https://werkstattl.com/legal/nativevoice-terms-of-use/), [Privacy Policy](https://werkstattl.com/legal/nativevoice-privacy/) and model card.
