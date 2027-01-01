import com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension
import com.google.gms.googleservices.GoogleServicesTask
import groovy.json.JsonOutput
import java.util.Properties
import java.net.URI
import java.util.zip.ZipFile
import java.security.KeyStore
import java.security.MessageDigest

plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.gms.google-services")
    id("com.google.firebase.crashlytics")
}
val local = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
fun config(name: String) = providers.gradleProperty(name).orNull ?: local.getProperty(name, "")
fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
val releaseApiUrl = config("impo.release.apiUrl").ifBlank { config("impo.apiUrl") }
val releaseClerkKey = config("impo.release.clerkKey").ifBlank { config("impo.clerkKey") }
val signingFile = rootProject.file(config("impo.signingProperties").ifBlank { "../.local/android/release/signing.properties" })
val signing = Properties().apply { if (signingFile.exists()) signingFile.inputStream().use { load(it) } }
val releaseVersionCode = config("impo.versionCode").ifBlank { "318" }.toInt()
val releaseVersionName = config("impo.versionName").ifBlank { "0.1.316" }
val gameRuntime = rootProject.file("../vendor/game-runtime")
val gameAssets = tasks.register<Sync>("copyGameRuntime") {
    from(File(gameRuntime, "minigames")) { exclude("gnm/**") }
    from(File(gameRuntime, "android-models/gnm")) { into("gnm") }
    from(listOf(File(gameRuntime, "minigames/gnm/basis.bin"), File(gameRuntime, "web/gnm/LICENSE-APACHE.txt"))) { into("gnm") }
    into(layout.buildDirectory.dir("generated/game-runtime/minigames"))
}
// Native decoder only. The user installs language packs separately on the device.
val tinyASR = rootProject.file("../scripts/client/rewind-asr")
val tinyDigest = "45d97b79e331297ce45ed2db14cf2ee7d0c56a68eb640ab2545ff9d3ec24627a"
val tinyJni = layout.buildDirectory.dir("generated/tinyasr/jni")
val prepareTiny = tasks.register("prepareTinyASR") {
    val archive = rootProject.file("../.local/vendor/tinyasr/$tinyDigest.zip")
    inputs.property("sha256", tinyDigest)
    outputs.dir(tinyJni)
    doLast {
        fun valid(file: File) = file.isFile && file.length() <= 8_000_000 &&
            MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) } == tinyDigest
        if (!valid(archive)) {
            archive.parentFile.mkdirs()
            val tmp = File.createTempFile("download", ".tmp", archive.parentFile)
            try {
                val url = URI("https://deps.impo.ai/rewind/tinyasr/v1/$tinyDigest/android.zip").toURL()
                val connection = url.openConnection().apply { connectTimeout = 30_000; readTimeout = 120_000 }
                connection.getInputStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                check(valid(tmp)) { "Invalid TinyASR archive" }
                check(tmp.renameTo(archive) || valid(archive))
            } finally { tmp.delete() }
        }
        ZipFile(archive).use { zip ->
            for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")) {
                val target = File(tinyJni.get().asFile, "$abi/libimpotiny.so")
                target.parentFile.mkdirs()
                zip.getInputStream(zip.getEntry("libs/$abi/libimpotiny.so")).use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
            }
        }
    }
}

// Where a release build goes: "apk" (impo.ai, checks impo.ai for updates) or "play" (asks Google Play for updates).
val distribution = config("impo.distribution")
require(distribution in setOf("", "apk", "play")) { "impo.distribution must be apk or play" }
gradle.taskGraph.whenReady {
    if (hasTask(":app:assembleRelease") && distribution != "apk") throw GradleException("The release APK is for impo.ai: pass -Pimpo.distribution=apk")
    if (hasTask(":app:bundleRelease") && distribution != "play") throw GradleException("The release bundle is for Google Play: pass -Pimpo.distribution=play")
}
android {
    namespace = "ai.impo"
    compileSdk = 36
    androidResources {
        noCompress += "tflite"
        generateLocaleConfig = true
        localeFilters.add("en")
        localeFilters.addAll(file("src/main/res").listFiles().orEmpty()
            .filter { it.name.startsWith("values-") && it.resolve("strings.xml").isFile }
            .map { it.name.removePrefix("values-") })
        localeFilters.addAll(listOf("zh-rCN", "zh-rTW", "zh-rHK"))
    }
    defaultConfig {
        applicationId = "ai.impo.android"
        minSdk = 28
        targetSdk = 36
        versionCode = releaseVersionCode
        versionName = releaseVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "API_BASE_URL", quoted(config("impo.apiUrl")))
        buildConfigField("String", "DISTRIBUTION", quoted(distribution.ifBlank { "apk" }))
        buildConfigField("String", "CLERK_PUBLISHABLE_KEY", quoted(config("impo.clerkKey")))
        for (field in listOf("appId", "apiKey", "senderId", "projectId")) {
            buildConfigField("String", "FIREBASE_" + field.uppercase(), quoted(config("impo.firebase.$field")))
        }
    }
    signingConfigs {
        create("release") {
            signing.getProperty("storeFile")?.let { storeFile = rootProject.file(it) }
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
            storeType = "PKCS12"
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("boolean", "STORY_PREVIEW", (config("impo.storyPreview") == "true").toString())
            buildConfigField("String", "FIREBASE_APPID", quoted(config("impo.firebase.debug.appId")))
            configure<CrashlyticsExtension> {
                mappingFileUploadEnabled = false
                nativeSymbolUploadEnabled = false
            }
        }
        release {
            isDebuggable = false
            isMinifyEnabled = true
            signingConfig = signingConfigs.getByName("release")
            buildConfigField("String", "API_BASE_URL", quoted(releaseApiUrl))
            buildConfigField("String", "CLERK_PUBLISHABLE_KEY", quoted(releaseClerkKey))
            configure<CrashlyticsExtension> {
                mappingFileUploadEnabled = true
                nativeSymbolUploadEnabled = true
                val symbols = files(layout.buildDirectory.dir("intermediates/merged_native_libs/release/mergeReleaseNativeLibs/out/lib"))
                config("impo.firebase.nativeSymbolsDir").takeIf { it.isNotBlank() }?.let { symbols.from(rootProject.file(it)) }
                unstrippedNativeLibsDir = symbols
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // The impo.ai APK carries 64-bit ARM native code only: the photo index (ONNX Runtime, ML Kit) for all four
            // ABIs would make it about 400 MB. Google Play splits a bundle by ABI itself.
            if (distribution == "apk") ndk { abiFilters += "arm64-v8a" }
        }
    }
    // A Play build has no photo-library permission and so no photo index (src/play/AndroidManifest.xml).
    if (distribution == "play") sourceSets.getByName("release").manifest.srcFile("src/play/AndroidManifest.xml")
    val channel = distribution.ifBlank { "apk" }
    sourceSets.getByName("main") {
        java.srcDir("src/$channel/java"); res.srcDir("src/$channel/res")
        java.srcDir(File(gameRuntime, "android/ai/impo/minigames"))
        assets.srcDir(layout.buildDirectory.dir("generated/game-runtime"))
        assets.srcDir(File(tinyASR, "Notices"))
        assets.srcDir(File(tinyASR, "Sources/RewindASR/Resources"))
        jniLibs.srcDir(tinyJni)
    }
    sourceSets.getByName("test").java.srcDir("src/test${channel.replaceFirstChar { it.uppercase() }}/java")
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true; buildConfig = true }
    packaging { resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/LICENSE.md", "META-INF/LICENSE-notice.md") }
    testOptions { unitTests.isReturnDefaultValues = true }
}
tasks.named("preBuild") { dependsOn(gameAssets, prepareTiny) }
val firebaseConfigs = listOf("debug", "release").associateWith { variant ->
    val appId = config(if (variant == "debug") "impo.firebase.debug.appId" else "impo.firebase.appId")
    val output = layout.projectDirectory.file("src/$variant/google-services.json")
    val generateConfig = tasks.register("generate${variant.replaceFirstChar { it.uppercase() }}FirebaseConfig") {
        val values = mapOf("appId" to appId, "apiKey" to config("impo.firebase.apiKey"),
            "senderId" to config("impo.firebase.senderId"), "projectId" to config("impo.firebase.projectId"))
        inputs.properties(values)
        outputs.file(output)
        onlyIf { appId.isNotBlank() }
        doLast {
            val file = output.asFile
            file.parentFile.mkdirs()
            file.writeText(JsonOutput.toJson(mapOf(
                "project_info" to mapOf("project_number" to values.getValue("senderId"), "project_id" to values.getValue("projectId")),
                "client" to listOf(mapOf(
                    "client_info" to mapOf("mobilesdk_app_id" to appId,
                        "android_client_info" to mapOf("package_name" to if (variant == "debug") "ai.impo.android.debug" else "ai.impo.android")),
                    "api_key" to listOf(mapOf("current_key" to values.getValue("apiKey"))),
                )),
                "configuration_version" to "1",
            )))
        }
    }
    generateConfig
}
tasks.withType<GoogleServicesTask>().configureEach {
    val variant = if (name.contains("Debug")) "debug" else "release"
    dependsOn(firebaseConfigs.getValue(variant))
    onlyIf { variant == "release" || config("impo.firebase.debug.appId").isNotBlank() }
}
tasks.matching { it.name == "generateCrashlyticsSymbolFileRelease" }.configureEach {
    dependsOn("mergeReleaseNativeLibs")
}
val validateReleaseConfiguration = tasks.register("validateReleaseConfiguration") {
    doLast {
        val endpoint = runCatching { URI(releaseApiUrl) }.getOrNull()
        check(endpoint?.scheme == "https" && !endpoint.host.isNullOrBlank() && endpoint.userInfo == null && endpoint.query == null && endpoint.fragment == null &&
            endpoint.host !in setOf("localhost", "127.0.0.1", "10.0.2.2") && !endpoint.host.endsWith(".invalid") && !endpoint.host.endsWith(".example")) {
            "Release requires a public HTTPS impo.release.apiUrl (or impo.apiUrl)."
        }
        check(releaseClerkKey.startsWith("pk_live_") && releaseClerkKey.length > 16) { "Release requires a live Clerk publishable key in impo.release.clerkKey (or impo.clerkKey)." }
        check(config("impo.firebase.appId") == "1:408785080605:android:a012b9e705320ad530d1f4" &&
            config("impo.firebase.projectId") == "impo-push" && config("impo.firebase.senderId") == "408785080605" &&
            config("impo.firebase.apiKey").isNotBlank()) { "Release requires the existing impo-push Firebase configuration for ai.impo.android." }
        check(releaseVersionCode > 0 && releaseVersionCode <= 2_100_000_000 && releaseVersionName.isNotBlank()) { "Release version code/name must be valid and increase for each publication." }
        check(signingFile.isFile) { "Missing private signing properties. Run npm run android:signing:init once; never replace an existing release key." }
        listOf("storeFile", "storePassword", "keyAlias", "keyPassword", "certificateSha256").forEach { name ->
            check(!signing.getProperty(name).isNullOrBlank()) { "Missing $name in private signing properties." }
        }
        val keyFile = rootProject.file(signing.getProperty("storeFile"))
        check(keyFile.isFile) { "Release keystore is missing. Restore the original signing key; do not generate a replacement." }
        val keys = KeyStore.getInstance("PKCS12").apply { keyFile.inputStream().use { load(it, signing.getProperty("storePassword").toCharArray()) } }
        check(keys.isKeyEntry(signing.getProperty("keyAlias"))) { "Release signing alias does not contain a private key." }
        val certificate = keys.getCertificate(signing.getProperty("keyAlias"))
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }
        check(fingerprint.equals(signing.getProperty("certificateSha256").replace(":", ""), ignoreCase = true)) { "Signing certificate changed. Restore the original release key." }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(validateReleaseConfiguration) }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation("com.github.PhilJay:MPAndroidChart:v3.1.0")
    implementation(files("../../.local/vendor/agenui-sdk/AGenUI-1.7.0-impo.1-android.aar"))
    // A release AAR has no Maven POM; these are its upstream runtime dependencies.
    implementation("com.squareup.picasso:picasso:2.8")
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.cardview:cardview:1.0.0")
    implementation("androidx.viewpager2:viewpager2:1.0.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation(platform("com.google.firebase:firebase-bom:34.19.0"))
    implementation("com.google.firebase:firebase-messaging")
    implementation("com.google.firebase:firebase-analytics")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    implementation(project(":client"))
    implementation(project(":voiceinput"))
    implementation("com.google.firebase:firebase-crashlytics")
    implementation("com.google.firebase:firebase-crashlytics-ndk")
    implementation("com.google.firebase:firebase-perf")
    implementation("com.android.billingclient:billing:9.1.0")
    implementation("com.google.android.play:app-update-ktx:2.1.0")
    implementation("com.google.android.play:review:2.0.2")
    implementation("com.android.installreferrer:installreferrer:2.2")
    implementation(platform("androidx.compose:compose-bom:2026.02.00"))
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.browser:browser:1.9.0")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.camera:camera-camera2:1.5.3")
    implementation("androidx.camera:camera-lifecycle:1.5.3")
    implementation("androidx.camera:camera-view:1.5.3")
    implementation("com.google.ai.edge.litert:litert:1.4.2")
    implementation("androidx.navigation:navigation-compose:2.9.7")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-transformer:1.11.1")
    implementation("androidx.media3:media3-effect:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("androidx.media3:media3-container:1.11.1")
    implementation("androidx.datastore:datastore-preferences:1.2.0")
    implementation("androidx.work:work-runtime-ktx:2.11.0")
    implementation("androidx.health.connect:connect-client:1.1.0")
    // The release the photo models' SDK is built and verified with (Silero VAD runs on it too).
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("com.google.mlkit:genai-speech-recognition:1.0.0-beta1")
    // Photo Recap's on-device index (contracts/photo-intelligence.md; npm run setup:photo-intelligence). Debug builds take
    // the debug AAR: development attestation and plain http to a local server.
    debugImplementation("com.photolife:photointelligence-debug:0.1.1")
    releaseImplementation("com.photolife:photointelligence:0.1.1")
    implementation("com.clerk:clerk-android-api:1.0.1")
    implementation("com.googlecode.libphonenumber:libphonenumber:9.0.34")
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("com.airbnb.android:lottie-compose:6.7.1")
    // A Family's Location tab, trails and photo maps: MapLibre Native with OpenFreeMap tiles (no key; OSM attribution).
    // The OpenGL ES build: `android-sdk` renders with Vulkan and declares Vulkan 1.0 a required feature, so Google
    // Play stopped offering the app to 3,066 devices that had it (Play release 163).
    implementation("org.maplibre.gl:android-sdk-opengl:13.7.1")
    implementation("io.noties.markwon:core:4.6.2")
    implementation("io.noties.markwon:ext-tables:4.6.2")
    implementation("io.noties.markwon:ext-strikethrough:4.6.2")
    implementation("io.noties.markwon:ext-latex:4.6.2")
    implementation("io.noties.markwon:inline-parser:4.6.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:5.3.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.02.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    // Matches the OkHttp 5 that Clerk brings into the app.
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:5.3.2")
}
