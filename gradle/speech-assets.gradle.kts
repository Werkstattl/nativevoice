import groovy.json.JsonSlurper
import groovy.json.JsonParserType
import java.io.DataOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.math.ln1p
import kotlin.math.roundToInt

// Only the frequency profiles are used, not the Java library or its dependencies.
// Combine everyday short messages and prose, giving each corpus equal weight.
fun compileLanguageProfiles(archive: File, output: File) {
    // Include related languages as negative examples so e.g. Dutch isn't forced into German.
    val codes = "de en es fr it pt ru hi nl pl da no sv ro tr fi cs vi id mr ne uk bg ca".split(" ")
    val rows = sortedMapOf<String, ByteArray>()
    ZipFile(archive).use { zip ->
        codes.forEachIndexed { index, code ->
            val profiles = listOfNotNull(
                zip.getEntry("languages/$code") ?: error("No language profile for $code"),
                zip.getEntry("languages.shorttext/$code")
            )
            val frequencies = mutableMapOf<String, Double>()
            for (entry in profiles) {
                val data = zip.getInputStream(entry).bufferedReader().use {
                    JsonSlurper().parse(it) as Map<*, *>
                }
                val totals = data["n_words"] as List<*>
                for ((key, count) in data["freq"] as Map<*, *>) {
                    val gram = (key as String).lowercase()
                    if (gram.length !in 2..3) continue
                    val total = (totals[gram.length - 1] as Number).toDouble()
                    val frequency = (count as Number).toDouble() / total / profiles.size
                    frequencies[gram] = frequencies.getOrDefault(gram, 0.0) + frequency
                }
            }
            for ((gram, frequency) in frequencies) {
                // Smoothed log weights in tenths, with less weight for less specific pairs.
                val weight = ln1p(frequency / 0.000002) * if (gram.length == 3) 10.0 else 2.5
                val row = rows.getOrPut(gram) { ByteArray(codes.size) }
                row[index] = weight.roundToInt().coerceAtMost(127).toByte()
            }
        }
    }
    output.parentFile.mkdirs()
    DataOutputStream(output.outputStream().buffered()).use { stream ->
        stream.writeUTF(codes.joinToString(" "))
        stream.writeInt(rows.size)
        for ((gram, weights) in rows) {
            stream.writeUTF(gram)
            stream.write(weights)
        }
    }
}

// Only build machines contact the model host. Both APK and bundle contain the same assets.
val prepareSpeechAssets by tasks.registering {
    val speechOutput = layout.buildDirectory.dir("generated/speechAssets")
    val manifest = file("pico.sha256")
    val cache = rootProject.file(".gradle/speech")
    val offline = gradle.startParameter.isOffline
    inputs.files(manifest, rootProject.file("gradle/speech-assets.gradle.kts"))
    outputs.dir(speechOutput)
    doLast {
        fun fetch(url: String, hash: String): File {
            val file = cache.resolve(hash)
            fun valid(candidate: File): Boolean = candidate.isFile &&
                MessageDigest.getInstance("SHA-256").digest(candidate.readBytes())
                    .joinToString("") { "%02x".format(it) } == hash
            if (valid(file)) return file
            check(!offline) { "Missing speech asset. Run :app:prepareSpeechAssets online to fetch $url" }
            cache.mkdirs()
            logger.lifecycle("Fetching ${url.substringAfterLast('/')}")
            val temp = File.createTempFile("download", ".part", cache)
            try {
                URI(url).toURL().openConnection().apply {
                    connectTimeout = 30_000
                    readTimeout = 90_000
                }.getInputStream().use { input -> temp.outputStream().use { input.copyTo(it) } }
                check(valid(temp)) { "SHA-256 mismatch for $url" }
                temp.copyTo(file, overwrite = true)
            } finally {
                temp.delete()
            }
            return file
        }

        val root = speechOutput.get().asFile
        root.deleteRecursively() // Do not package stale files after a model revision changes.
        compileLanguageProfiles(
            fetch("https://repo.maven.apache.org/maven2/com/optimaize/languagedetector/language-detector/0.6/language-detector-0.6.jar",
                "f53ecc3d71da9ebc82edd10fb35638d32e8b9d849273dd717a021eca02f2278d"),
            root.resolve("language/profiles.bin")
        )
        val pico = root.resolve("pico").apply { mkdirs() }
        val model = "https://huggingface.co/KittenML/kitten-tts-2-pico/resolve/a5632deac7d92f6178db814d933eba746a97f2dc"
        manifest.readLines().forEach { line ->
            val (hash, name) = line.split("  ")
            val source = fetch("$model/$name", hash)
            if (name.endsWith(".onnx")) {
                source.copyTo(pico.resolve(name), overwrite = true)
            } else {
                // NPZ contains one little-endian [510,256] float32 NPY table per voice.
                // Strip the NumPy headers here so Android can seek directly to a single row.
                ZipFile(source).use { zip ->
                    zip.entries().asSequence().forEach { entry ->
                        require(entry.name.matches(Regex("[a-z]+[.]npy")))
                        val bytes = zip.getInputStream(entry).use { it.readBytes() }
                        val header = bytes.decodeToString(1, 128)
                        require(header.startsWith("NUMPY\u0001\u0000v\u0000") &&
                            "'<f4'" in header && "'fortran_order': False" in header &&
                            "(510, 256)" in header && bytes.size == 128 + 510 * 256 * 4)
                        pico.resolve(entry.name.removeSuffix(".npy") + ".f32").outputStream().use {
                            // At most 350 phonemes + 3 framing tokens. No request can use later rows.
                            it.write(bytes, 128, 353 * 256 * 4)
                        }
                    }
                }
            }
        }

        // Combine US Misaki and CMU pronunciations in priority order, sorted for binary search.
        val misaki = "https://raw.githubusercontent.com/hexgrad/misaki/fba1236595f2d2bf21d414ba6e57d25256afada3/misaki/data"
        val words = sortedMapOf<String, String>()
        fun addDictionary(url: String, hash: String) {
            val entries = JsonSlurper().setType(JsonParserType.INDEX_OVERLAY)
                .parseText(fetch(url, hash).readText()) as Map<*, *>
            for ((word, value) in entries) {
                val phones = if (value is Map<*, *>) value["DEFAULT"] else value
                if (phones is String && phones.isNotBlank()) words.putIfAbsent(word as String, phones)
            }
        }
        addDictionary("$misaki/us_gold.json", "dc414872a49a28ae6c141463d502fd945f3b2fde040484fdc47d00cc4612686f")
        addDictionary("$misaki/us_silver.json", "de8f67be911bb6c659187b4a65fd966b6a30e56350e0f790d763210b053ac475")
        addDictionary("$model/g2p/cmu_misaki_us.json", "ae564e1a76df3501058a5ec99d135d016759c9475042fb6c3811374daee1ef04")
        pico.resolve("en.tsv").bufferedWriter().use { writer ->
            words.forEach { (word, phones) -> writer.write("$word\t$phones\n") }
        }

        // Ship the matching GPL source next to the filter's source and rebuild instructions.
        fetch("https://codeload.github.com/espeak-ng/espeak-ng/tar.gz/refs/tags/1.52.0",
            "bb4338102ff3b49a81423da8a1a158b420124b055b60fa76cfb4b18677130a23")
            .copyTo(root.resolve("licenses/phonemizer/espeak-ng-1.52.0.tgz"), overwrite = true)
    }
}
tasks.named("preBuild") { dependsOn(prepareSpeechAssets) }
