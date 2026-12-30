# Build and run

Use JDK 21, Android SDK Platform 37.0, Android SDK Build-Tools 37.0.0 and the included Gradle wrapper. Set `ANDROID_HOME` or configure `sdk.dir` in your local `local.properties`. Use Android 8.0 or later on an `arm64-v8a` or `armeabi-v7a` device. On Apple Silicon select an ARM64 emulator image.

Use a test device without the Play version installed. Debug builds use the same application ID and a different signing key, so they cannot upgrade a Play installation. Uninstalling the app can erase local drafts, history and favorites.

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
adb devices -l
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.werkstattl.englisay2/com.werkstattl.nativevoice.MainActivity
```

The first build needs internet access on the build machine. [The asset task](../gradle/speech-assets.gradle.kts) downloads pinned files from Hugging Face, GitHub and Maven Central, checks SHA-256 and caches them under `.gradle/speech`. Run `./gradlew :app:prepareSpeechAssets` to warm this cache separately. After Gradle dependencies are cached, `--offline` works even after `:app:clean`. No Python installation, Git LFS checkout, Play asset pack or first-run model download is needed.

## Local release builds

Install Android NDK r28c (`ndk;28.2.13676358`) in the SDK before building a release. Gradle uses its LLVM tools to separate native debug information from the installed binaries. No native compilation is needed for an ordinary release.

Debug builds and tests require no release key. Without a local `keystore.properties`, release builds are unsigned. To sign your own build, keep the keystore outside this checkout and create an untracked `keystore.properties` in the repository root. Set `storeFile` to an absolute path, and provide `storePassword`, `keyAlias` and `keyPassword` locally. Never share that file, the keystore or signed release artifacts in a pull request.

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease :app:bundleRelease
bundletool validate --bundle=app/build/outputs/bundle/release/app-release.aab
```

Release builds use R8 to optimize code and resources. The [ONNX Runtime rules](../app/src/release/keepRules/onnxruntime.keep) preserve its JNI entry points. Gradle writes `app/build/outputs/mapping/release/mapping.txt` and embeds it in the AAB for Google Play. Keep a copy with the exact bundle for each version code to decode crash reports later.

`bundleRelease` runs `verifyReleaseNativeSymbols` on the finished AAB. For both ARM ABIs it checks matching ELF build IDs and separate symbol tables for the pronunciation filter and ONNX Runtime JNI bridge, plus source and line information for the filter. Play reads the symbols from the bundle metadata; no separate upload is needed. Archive `app/build/outputs/verified-symbols/release/native-debug-symbols.zip` with that exact AAB and mapping. Do not distribute a bundle if verification fails. Pre-stripped dependencies such as the ONNX Runtime core cannot gain debug information from this step.

## Instrumentation tests

Use a dedicated ARM device or emulator set to English for instrumentation tests. The UI tests change local input, history, favorites, language, speaker, speed and generation count.

```sh
./gradlew :app:connectedDebugAndroidTest
```

[SystemReaderTest](../app/src/androidTest/java/com/werkstattl/nativevoice/system/SystemReaderTest.kt) explicitly selects this package, checks the voice catalog and exercises an Android client writing a temporary WAV without changing the system default. Also test a real reader offline: start a chapter, change voices and speed, skip during preparation, stop and resume, and check that PocketAloud's draft and library have not changed.

The tests cover all voices, localized examples, language switching, long text, speed, pronunciation, signal levels, playback state and WAV files. Sharing tests check that playback starts before the full text is ready, that pause and seek survive activity recreation and that cancellation or replacement drops incomplete audio. Additional tests exercise system media controls with the screen activity stopped, audio focus interruptions, link-only shares, history retention and favorite replay. On Android 10 and newer the export test writes and removes a uniquely named WAV in Downloads.

To keep test WAVs in the debug app's cache for listening, add `-Pandroid.testInstrumentationRunnerArguments.exportSamples=true` to the connected test task. For example, copy a sample using `adb exec-out run-as com.werkstattl.englisay2 cat cache/de-Anna.wav > Anna.wav` while the test app is installed.

### Device setup

For the Android emulator, run `emulator -list-avds`, then `emulator -avd <name>` with an ARM64 image. Check the ABI with `adb shell getprop ro.product.cpu.abi`. If multiple devices are connected, use `adb -s <serial>` to target the intended device.

For wireless debugging on Android 11 or later, connect both devices to the same network and enable **Developer options → Wireless debugging**. Open **Pair device with pairing code**, run `adb pair <ip>:<pairing-port>` and enter the code. Then use `adb connect <ip>:<debug-port>` with the port on the main wireless debugging screen. On older Android versions, connect via USB and run `adb tcpip 5555` before connecting over Wi-Fi.

For manual Play distribution, declare the user-initiated `mediaPlayback` foreground service under **App content** and supply a video link. See [Google Play's foreground service instructions](https://support.google.com/googleplay/android-developer/answer/13392821).

## Rebuild the pronunciation filter

The filter binaries and pronunciation data are checked in. The [matching eSpeak NG source archive](https://codeload.github.com/espeak-ng/espeak-ng/tar.gz/refs/tags/1.52.0) is downloaded and verified by `:app:prepareSpeechAssets`. To rebuild them on macOS or Linux, install CMake, make, tar, zip, shasum and Android NDK r28c. Run from the repository root after preparing the speech assets.

```sh
./gradlew :app:prepareSpeechAssets
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
sh app/src/main/assets/licenses/phonemizer/build.sh app/src/main \
  app/build/generated/speechAssets/licenses/phonemizer/espeak-ng-1.52.0.tgz
```

Keep the checked-in `jniLibs` executables **unstripped** so Gradle can extract their symbols. The native executables use Android's library naming convention so the package manager extracts them to the read-only native library directory. Keep legacy native packaging enabled for both APK and bundle installs. The filter uses UTF-8 over standard input and output. Only its dictionary data is unpacked to private app storage.
