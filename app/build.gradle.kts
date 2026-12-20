plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val kikuAbis: List<String> = (providers.gradleProperty("kiku.abis").orNull ?: "arm64-v8a")
    .split(',').map(String::trim).filter(String::isNotEmpty)
val publicBundle = providers.gradleProperty("kiku.publicBundle").orNull == "true"
if (publicBundle) {
    require(listOf("kiku.localPreview", "kiku.environmentAssets", "kiku.offline", "kiku.xasrDiagnostic",
        "kiku.untrimmedPlaybackDiagnostic").none { providers.gradleProperty(it).isPresent }) {
        "The GitHub release cannot use private model sets, diagnostics or preview signing"
    }
}
val offline = if (publicBundle) "full" else providers.gradleProperty("kiku.offline").orNull.orEmpty()
require(offline in listOf("", "speech", "full")) { "Choose speech or full for kiku.offline" }
if (offline.isNotEmpty()) {
    require(kikuAbis == listOf("arm64-v8a") && providers.gradleProperty("kiku.specialists").orNull != "false")
    require(offline != "full" || providers.gradleProperty("kiku.native").orNull == "true") {
        "The full edition requires -Pkiku.native=true for local notes and search"
    }
}
val audioQuality = offline == "full" && providers.gradleProperty("kiku.environmentAssets").orNull?.let { root ->
    listOf("dpdfnet2", "nearfield_v5", "frcrn_se_16k", "flatsepreformer").all {
        file(root).resolve("environment/$it.onnx").isFile
    }
} == true
val xasrDiagnostic = providers.gradleProperty("kiku.xasrDiagnostic").orNull?.toBoolean() == true
val untrimmedPlaybackDiagnostic = providers.gradleProperty("kiku.untrimmedPlaybackDiagnostic").orNull == "true"
check(!xasrDiagnostic || kikuAbis == listOf("arm64-v8a")) {
    "The X-ASR diagnostic APK only supports kiku.abis=arm64-v8a."
}

android {
    namespace = "com.kiku.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.kiku.app"
        buildConfigField("String", "OFFLINE_EDITION", "\"" + offline + "\"")
        buildConfigField("boolean", "AUDIO_QUALITY", audioQuality.toString())
        buildConfigField("boolean", "PUBLIC_BUNDLE", publicBundle.toString())
        if (!publicBundle && offline.isNotEmpty()) applicationIdSuffix = ".offline.$offline"
        manifestPlaceholders["kikuLabel"] = "Kiku"
        // Android 12: AudioPlaybackCapture is mature and AudioRecordingCallback UIDs exist (ADR-0003, ADR-0017).
        minSdk = 31
        targetSdk = 36
        versionCode = (findProperty("kiku.versionCode") as String?)?.toInt() ?: 9
        versionName = findProperty("kiku.versionName") as String? ?: "0.1.8"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "UNTRIMMED_PLAYBACK_DIAGNOSTIC", "false")
        // arm64 by default: the vendored sherpa-onnx AAR ships arm64-v8a alone (ADR-0011), so a 32-bit APK could
        // package but never transcribe. Overridable so an x86_64 emulator can run the *platform* probes, which
        // do not touch sherpa at all (see scripts/probe-device-contracts.sh).
        ndk { abiFilters += kikuAbis }
    }

    if (offline.isNotEmpty()) {
        val staged = file(providers.gradleProperty("kiku.offlineAssets").get())
        require(staged.resolve("kiku").isDirectory) { "Stage the matching Kiku model assets first" }
        if (publicBundle) require(staged.list()?.toSet() == setOf(
            "kiku", "Kiku-models.txt", "Apache-2.0.txt", "model-sources.json"
        )) { "Use a clean directory from scripts/package_public.py" }
        sourceSets.getByName("main").assets.srcDir(staged)
        androidResources.noCompress += "bin"
        providers.gradleProperty("kiku.environmentAssets").orNull?.let { source ->
            require(file(source).resolve("environment/dpdfnet2.onnx").isFile) { "Missing environment model" }
            sourceSets.getByName("main").assets.srcDir(file(source))
            if (audioQuality) sourceSets.getByName("main").assets.srcDir(rootProject.file("scripts/licenses/quality"))
            androidResources.noCompress += "onnx"
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "UNTRIMMED_PLAYBACK_DIAGNOSTIC", untrimmedPlaybackDiagnostic.toString())
        }
        release {
            // Explicit opt-in for private installs only. Default releases still require external signing.
            if (providers.gradleProperty("kiku.localPreview").orNull == "true") {
                require(offline.isNotEmpty() && !xasrDiagnostic && !untrimmedPlaybackDiagnostic)
                signingConfig = signingConfigs.getByName("debug")
            }
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        // The Shizuku user-service contract is an AIDL interface (ADR-0003).
        aidl = true
    }

    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
        jniLibs {
            useLegacyPackaging = true
            // Both AARs contain a 32-bit x86 ORT; filter unused ABIs before duplicate checking.
            if ("x86" !in kikuAbis) excludes += "**/x86/*.so"
            if (xasrDiagnostic) {
                // AAR merge can see extra ABIs even after ndk.abiFilters; do not pick an arbitrary ORT copy.
                excludes += setOf("**/armeabi-v7a/*.so", "**/x86/*.so", "**/x86_64/*.so")
                keepDebugSymbols += "**/libonnxruntime*.so"
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // litertlm-android (opt-in) resolves Kotlin stdlib 2.4 while the compiler is 2.2; the JVM ABI is stable.
        if ((findProperty("kiku.litertlm") as String?)?.toBoolean() == true) {
            freeCompilerArgs.add("-Xskip-metadata-version-check")
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":pipeline"))
    implementation(libs.okhttp)
    implementation(project(":ml"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.material3)

    // Session playback (ADR-0025: the transcript is seekable). ExoPlayer is the only media dependency.
    implementation(libs.media3.exoplayer)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)

    // Privileged capture tier (ADR-0003): capability/liveness checks and the shell-UID user service.
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    // Pure JVM tests: the capture timebase, tape alignment and recognition option mapping have no Android types.
    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)

    // The contract probes in app/src/androidTest need nothing but androidx.test.
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    // Instrumented UI tests drive the real KikuApp against a test-only AppController; the manifest module
    // supplies the empty host activity, so no production fake is ever packaged.
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
