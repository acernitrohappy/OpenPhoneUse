import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.aboutlibraries)
}

android {
    namespace = "com.phoneuse"
    compileSdk = 37

    defaultConfig {
        // GOLOS K25: an application id of its own, so GOLOS and the original OpenPhoneUse (com.phoneuse) can be
        // installed side by side. The namespace and the Kotlin packages stay com.phoneuse (internal only).
        applicationId = "com.golosai.app"
        minSdk = 30
        targetSdk = 36
        versionCode = 87
        versionName = "0.6.27"
        // GOLOS K20 (audit finding 8): tool calls and their results (typed text, screens, messages) go to logcat
        // (tag PU_TRACE) only in a build made with -Pgolos.trace=true; off in every other build, debug ones too.
        buildConfigField("boolean", "PU_TRACE", (project.findProperty("golos.trace")?.toString() == "true").toString())
    }

    // The release key stays outside the repository: in ~/.openphoneuse/keystore.properties on the maintainer's
    // machine, or in RELEASE_* environment variables in the release workflow. A build without either stays unsigned.
    val releaseKeys = Properties().apply {
        val file = File(System.getProperty("user.home"), ".openphoneuse/keystore.properties")
        if (file.isFile) file.inputStream().use { load(it) }
        mapOf(
            "storeFile" to "RELEASE_STORE_FILE",
            "storePassword" to "RELEASE_STORE_PASSWORD",
            "keyAlias" to "RELEASE_KEY_ALIAS",
            "keyPassword" to "RELEASE_KEY_PASSWORD",
        ).forEach { (key, env) -> System.getenv(env)?.takeIf { it.isNotEmpty() }?.let { setProperty(key, it) } }
    }
    signingConfigs {
        if (releaseKeys.isNotEmpty()) create("release") {
            storeFile = file(releaseKeys.getProperty("storeFile"))
            storePassword = releaseKeys.getProperty("storePassword")
            keyAlias = releaseKeys.getProperty("keyAlias")
            keyPassword = releaseKeys.getProperty("keyPassword")
        }
    }
    buildTypes {
        // GOLOS 0.6.1: in GOLOS build, when the owner's key is in the repository secrets (GOLOS_SIGN_DEBUG=1), the
        // test APK is signed with it too, so each new build installs over the last one and keeps the downloaded models.
        debug {
            if (System.getenv("GOLOS_SIGN_DEBUG") == "1") signingConfigs.findByName("release")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro", "sherpa-onnx-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // User-facing text follows the device language (i18n/Lang); tests pin it to Korean.
        unitTests.all {
            it.systemProperty("user.language", "ko")
            it.systemProperty("user.country", "KR")
            // A failing assertion prints its message in the CI log (expected vs. actual), not only its line.
            it.testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
        }
    }
    // Compressed dex keeps the download small enough to attach to an email (about 75MB uncompressed).
    packaging {
        dex { useLegacyPackaging = true }
        // sherpa-onnx (voice/Sherpa*) ships four ABIs and three native libraries. Only its JNI library and
        // onnxruntime are loaded, and only on arm64 phones; elsewhere voice falls back to the system engines.
        jniLibs {
            excludes += listOf(
                "**/libsherpa-onnx-c-api.so",
                "**/libsherpa-onnx-cxx-api.so",
                "**/armeabi-v7a/libsherpa-onnx-jni.so",
                "**/armeabi-v7a/libonnxruntime.so",
                "**/x86/libsherpa-onnx-jni.so",
                "**/x86/libonnxruntime.so",
                "**/x86_64/libsherpa-onnx-jni.so",
                "**/x86_64/libonnxruntime.so",
            )
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

/**
 * Downloads [url] to [output] once and checks it against [sha256]; a file that does not match fails the build and
 * is not kept. A file already there is checked again whenever the task runs.
 */
abstract class VerifiedDownload : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:OutputFile abstract val output: RegularFileProperty

    @TaskAction
    fun download() {
        val target = output.get().asFile
        val want = sha256.get().lowercase()
        if (target.isFile && sha256Of(target) == want) return
        target.parentFile.mkdirs()
        val part = File(target.parentFile, "${target.name}.${System.nanoTime()}.part")
        var lastError: Exception? = null
        for (attempt in 1..3) {
            try {
                val connection = URI(url.get()).toURL().openConnection() as HttpURLConnection
                connection.connectTimeout = 30_000
                connection.readTimeout = 120_000
                connection.instanceFollowRedirects = true
                try {
                    if (connection.responseCode != 200) throw GradleException("HTTP ${connection.responseCode} for ${url.get()}")
                    connection.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
                } finally {
                    connection.disconnect()
                }
                lastError = null
                break
            } catch (e: Exception) {
                lastError = e
                part.delete()
                logger.warn("Download attempt $attempt of ${url.get()} failed: ${e.message}")
                Thread.sleep(5_000L * attempt)
            }
        }
        lastError?.let { throw GradleException("Could not download ${url.get()}", it) }
        val got = sha256Of(part)
        if (got != want) {
            part.delete()
            throw GradleException("SHA-256 mismatch for ${url.get()}: expected $want, got $got")
        }
        Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        logger.lifecycle("Downloaded ${target.name} (${target.length()} bytes, sha256 $got)")
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

// sherpa-onnx (k2-fsa, Apache 2.0): on-device speech recognition and speech for voice/ (GOLOS K10). It is published
// only as an AAR on the project's GitHub releases, so the build fetches that file and checks its SHA-256 (pinned in
// gradle/libs.versions.toml). Nothing unchecked is used, and no binary is kept in the repository.
val sherpaOnnxVersion = libs.versions.sherpaOnnx.get()
val sherpaOnnxAar = tasks.register<VerifiedDownload>("sherpaOnnxAar") {
    url.set("https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaOnnxVersion/sherpa-onnx-$sherpaOnnxVersion.aar")
    sha256.set(libs.versions.sherpaOnnxAarSha256.get())
    output.set(File(gradle.gradleUserHomeDir, "caches/golos/sherpa-onnx/sherpa-onnx-$sherpaOnnxVersion.aar"))
}

// The debug APK's size and native libraries, printed after each debug build (the build log keeps the numbers).
val golosApkReport = tasks.register("golosApkReport") {
    val apkDir = layout.buildDirectory.dir("outputs/apk/debug")
    doLast {
        apkDir.get().asFile.listFiles { f -> f.extension == "apk" }.orEmpty().forEach { apk ->
            println("GOLOS APK ${apk.name}: ${apk.length()} bytes")
            ZipFile(apk).use { zip ->
                zip.entries().asSequence().filter { it.name.endsWith(".so") }.sortedBy { it.name }.forEach {
                    println("GOLOS APK   ${it.name}: ${it.size} bytes, stored ${it.compressedSize}")
                }
            }
        }
    }
}
tasks.configureEach { if (name == "assembleDebug") finalizedBy(golosApkReport) }

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.text.google.fonts)
    implementation(libs.activity.compose)
    implementation(libs.fragment) // A library brings 1.1.0, too old for registerForActivityResult (release lint).
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.datastore.preferences)
    implementation(libs.lifecycle.runtime)
    implementation(libs.lifecycle.service)
    implementation(libs.savedstate)
    implementation(libs.exifinterface)
    implementation(libs.osmdroid)
    implementation(libs.window)
    // Place routines: geofences (Galaxy phones have Play services; without them place routines are off).
    implementation(libs.play.services.location)
    // Home-screen widgets (widget/): Glance, and WorkManager for the Today brief's background refresh.
    implementation(libs.glance.appwidget)
    implementation(libs.glance.material3)
    implementation(libs.work.runtime)
    // Claude (Anthropic API key). Its Jackson Kotlin module needs kotlin-reflect at the compiler's version.
    implementation(libs.anthropic.java)
    implementation(libs.kotlin.reflect)
    // The local model provider (model/local): LiteRT-LM runs a .litertlm model (Gemma 4 E2B) on the phone, no network.
    implementation(libs.litertlm.android)
    // Local speech recognition and text-to-speech (voice/Sherpa*); models are downloaded at run time, not bundled.
    implementation(files(sherpaOnnxAar.flatMap { it.output }))
    // Unpacks the downloaded .tar.bz2 voice models (model/manager/ModelUnpacker); nothing is fetched by it.
    implementation(libs.commons.compress)
    // GOLOS K79: reads GOLOS PC's pairing QR code from the camera frames (ui/settings/QrScanner); the camera itself is
    // the platform's Camera2, no camera library.
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    // Runs the chat.db schema and its FTS queries on real SQLite in JVM tests.
    testImplementation(libs.sqlite.jdbc)
}
