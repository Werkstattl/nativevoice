# Third-party notices

These notices describe the components used by PocketAloud (formerly NativeVoice). Each license applies to its respective component.

## Android app origins

PocketAloud started from [Supertonic TTS for Android by SUP3RMASS1VE (v3.1.2)](https://github.com/SUP3RMASS1VE/SuperTonic-TTS-Andriod/tree/v3.1.2#license). Its README licenses the **app code** under MIT. See also [Supertone's original example code license](https://github.com/supertone-oss-archive/supertonic/blob/main/LICENSE). PocketAloud has since replaced the speech engine and changed the player, user interface and Android integrations. This tree does **not** distribute Supertonic model weights.

[MIT copyright and permission notice](app/src/main/assets/licenses/Android-app-origins.txt) (also included in the app).

## Current speech components

- The [component notices](app/src/main/assets/licenses/NOTICE.txt) identify the model, voice packs, dictionaries, runtime, language profiles, audio processing and modifications. See the [license texts](app/src/main/assets/licenses/) and [pinned asset downloads](gradle/speech-assets.gradle.kts).
- The standalone pronunciation filter (`libipa.so` for both ARM ABIs) and the bundled pronunciation data use eSpeak NG 1.52.0 under [GPLv3 or later](app/src/main/assets/licenses/GPL-3.0.txt). The corresponding [upstream source archive](https://codeload.github.com/espeak-ng/espeak-ng/tar.gz/refs/tags/1.52.0), [filter source and build scripts](app/src/main/assets/licenses/phonemizer/) and [rebuild instructions](docs/BUILDING.md#rebuild-the-pronunciation-filter) are available without signing credentials.

## Build and platform libraries

The [Gradle wrapper](https://github.com/gradle/gradle/blob/v9.1.0/LICENSE) is distributed under [Apache 2.0](app/src/main/assets/licenses/Apache-2.0.txt). The [version catalog](gradle/libs.versions.toml) and [app build](app/build.gradle.kts) list the Android dependencies. Google Play Billing and In-App Review are Google SDKs and are not relicensed by this project.
