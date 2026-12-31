import com.android.build.api.artifact.SingleArtifact
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

apply(from = rootProject.file("gradle/speech-assets.gradle.kts"))

android {
    sourceSets.getByName("main").assets.directories.add("build/generated/speechAssets")
    sourceSets.getByName("test").resources.directories.add("build/generated/speechAssets/language")
    namespace = "com.werkstattl.nativevoice"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    val signingFile = rootProject.file("keystore.properties")
    if (signingFile.isFile) {
        val credentials = Properties().apply {
            signingFile.inputStream().use { load(it) }
        }
        signingConfigs.create("release") {
            storeFile = rootProject.file(credentials.getProperty("storeFile"))
            storePassword = credentials.getProperty("storePassword")
            keyAlias = credentials.getProperty("keyAlias")
            keyPassword = credentials.getProperty("keyPassword")
        }
    }

    defaultConfig {
        applicationId = "com.werkstattl.englisay2"
        minSdk = 26
        targetSdk = 36
        versionCode = 30
        versionName = "1.2.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a"))
        }
    }

    androidResources {
        noCompress += listOf("onnx", "f32")
    }

    // Keep all UI translations available when switching languages without a connection.
    bundle {
        language { enableSplit = false }
    }

    buildTypes {
        release {
            ndk.debugSymbolLevel = "FULL"
            signingConfig = signingConfigs.findByName("release")
            optimization {
                enable = true
            }
        }
    }

    packaging {
        jniLibs {
            // The standalone IPA filter must be extracted into nativeLibraryDir.
            useLegacyPackaging = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.media3.common)
    implementation(libs.onnxruntime.android)
    implementation(libs.gson)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.datastore.preferences)
    // AGPL section 7 permission for these two SDKs: app/src/main/assets/licenses/NativeVoice.txt.
    implementation(libs.play.billing)
    implementation(libs.play.review)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

androidComponents.onVariants { variant ->
    variant.packaging.jniLibs.useLegacyPackagingFromBundle.set(true)
}

// Check the final bundle, not just the unstripped inputs or the APK's symbol ZIP.
androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val bundle = variant.artifacts.get(SingleArtifact.BUNDLE)
    val ndk = androidComponents.sdkComponents.ndkDirectory
    val archive = layout.buildDirectory.file("outputs/verified-symbols/release/native-debug-symbols.zip")
    val verify = tasks.register("verifyReleaseNativeSymbols") {
        inputs.file(bundle)
        outputs.file(archive)
        doLast {
            val prebuilt = ndk.get().asFile.resolve("toolchains/llvm/prebuilt")
            val readelf = prebuilt.listFiles().orEmpty().flatMap { host ->
                listOf(host.resolve("bin/llvm-readelf"), host.resolve("bin/llvm-readelf.exe"))
            }.singleOrNull { it.isFile } ?: error("Install Android NDK r28c to verify release symbols")

            ZipFile(bundle.get().asFile).use { aab ->
                fun inspect(path: String): String {
                    val entry = aab.getEntry(path) ?: error("Missing $path; check NDK and debugSymbolLevel")
                    val elf = temporaryDir.resolve("input.elf")
                    aab.getInputStream(entry).use { input -> elf.outputStream().use { input.copyTo(it) } }
                    val process = ProcessBuilder(readelf.path, "-W", "-S", "-n", elf.path)
                        .redirectErrorStream(true).start()
                    val report = process.inputStream.bufferedReader().use { it.readText() }
                    check(process.waitFor() == 0) { "Cannot inspect $path: $report" }
                    return report
                }
                fun buildId(report: String, path: String) = Regex("Build ID: ([0-9a-f]+)")
                    .find(report)?.groupValues?.get(1) ?: error("No build ID for $path")

                val prefix = "BUNDLE-METADATA/com.android.tools.build.debugsymbols/"
                val paths = listOf("arm64-v8a", "armeabi-v7a").flatMap { abi ->
                    listOf("$abi/libipa.so", "$abi/libonnxruntime4j_jni.so")
                }
                for (path in paths) {
                    val binary = inspect("base/lib/$path")
                    val debug = inspect("$prefix$path.dbg")
                    check(buildId(binary, path) == buildId(debug, "$path.dbg")) { "Wrong symbols for $path" }
                    check(".symtab " in debug && ".symtab " !in binary) { "Expected separate symbols for $path" }
                    if (path.endsWith("/libipa.so")) {
                        check(".debug_info " in debug && ".debug_line " in debug) { "Missing DWARF for $path" }
                    }
                }
                ZipOutputStream(archive.get().asFile.outputStream().buffered()).use { zip ->
                    for (path in paths) {
                        zip.putNextEntry(ZipEntry("$path.dbg").apply { time = 0 })
                        aab.getInputStream(aab.getEntry("$prefix$path.dbg")).use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
        }
    }
    tasks.matching { it.name == "bundleRelease" }.configureEach { dependsOn(verify) }
}
