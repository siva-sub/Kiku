plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

// Debug builds may omit the native target so the ASR-only paths still compile; a release that omits
// the real text runtime is refused by the check at the bottom of this file.
val nativeEnabled = (findProperty("kiku.native") as String?)?.toBoolean() == true

// Desert Ant SDKs are opt-in: -Pkiku.desertant=true adds their Maven dependencies and compiles the adapters.
// The default build stays dependency-free, so a clone without the flag does not need the AARs.
val desertAntEnabled = (findProperty("kiku.desertant") as String?)?.toBoolean() == true

// FUTO asr4all speaker embeddings are opt-in too: -Pkiku.futo=true adds ONNX Runtime and its adapter.
val futoEnabled = (findProperty("kiku.futo") as String?)?.toBoolean() == true

// Experimental fixed-state X-ASR diagnostic. No catalogue entry or app dispatch is enabled.
val xasrEnabled = (findProperty("kiku.xasrDiagnostic") as String?)?.toBoolean() == true
val revisionEnabled = (findProperty("kiku.scratchRevisions") as String?)?.toBoolean() == true
check(!revisionEnabled || (xasrEnabled && !nativeEnabled)) {
    "Scratch beam experiments require kiku.xasrDiagnostic=true and kiku.native=false."
}

// LFM3 text models run through LiteRT-LM rather than llama.cpp; opt-in so the default APK stays lean.
val liteRtLmEnabled = (findProperty("kiku.litertlm") as String?)?.toBoolean() == true

// Moonshine Voice: streaming ASR + streaming diarization (speaker spans) through its Android AAR.
val moonshineEnabled = (findProperty("kiku.moonshine") as String?)?.toBoolean() == true
val specialistsEnabled = (findProperty("kiku.specialists") as String?)?.toBoolean() ?: !moonshineEnabled
check(!(xasrEnabled || specialistsEnabled) || !moonshineEnabled) {
    "X-ASR and language ID require the pinned ORT JNI pair; disable kiku.moonshine for this build."
}

android {
    namespace = "com.kiku.ml"
    compileSdk = 36

    defaultConfig {
        minSdk = 31
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        if (findProperty("kiku.isolatedSpeechProbe") == "true") {
            testApplicationId = "com.kiku.ml.specialists.test"
        }
        // Every supported phone is arm64. CI passes -Pkiku.abis=arm64-v8a so native code compiles once.
        val abis = (findProperty("kiku.abis") as String?)?.split(",") ?: listOf("arm64-v8a", "x86_64")
        ndk { abiFilters += abis }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            // Vendor NPU libraries are dlopen'd by path from the extracted native lib dir and must keep their
            // bytes: useLegacyPackaging extracts them, keepDebugSymbols stops the strip (ADR-0019).
            useLegacyPackaging = true
            keepDebugSymbols += "**/*.so"
            if (specialistsEnabled) excludes += "**/x86/*.so"
            if (desertAntEnabled) {
                // Desert Ant's core AAR bundles LiteRT and so does Kiku's own LiteRT dependency.
                pickFirsts += "**/libLiteRt*.so"
            }
            if (futoEnabled || moonshineEnabled) {
                // The existing optional runtimes may share this soname. The X-ASR diagnostic does
                // not opt into ambiguous pickFirst packaging for its pinned Java/JNI pair.
                pickFirsts += "**/libonnxruntime.so"
            }
        }
    }

    if (desertAntEnabled) {
        sourceSets.getByName("main").java.srcDir("src/desertant/kotlin")
    }

    if (futoEnabled) {
        sourceSets.getByName("main").java.srcDir("src/futo/kotlin")
        sourceSets.getByName("test").java.srcDir("src/futoTest/kotlin")
        sourceSets.getByName("androidTest").java.srcDir("src/futoAndroidTest/kotlin")
    }

    if (specialistsEnabled) {
        sourceSets.getByName("main").java.srcDir("src/specialists/kotlin")
        sourceSets.getByName("test").java.srcDir("src/specialistsTest/kotlin")
        sourceSets.getByName("androidTest").java.srcDir("src/specialistsAndroidTest/kotlin")
    } else {
        sourceSets.getByName("main").java.srcDir("src/noSpecialists/kotlin")
    }

    if (xasrEnabled) {
        sourceSets.getByName("main").java.srcDir("src/xasr/kotlin")
        sourceSets.getByName("test").java.srcDir("src/xasrTest/kotlin")
    }

    if (desertAntEnabled) {
        sourceSets.getByName("androidTest").java.srcDir("src/desertantAndroidTest/kotlin")
    }

    if (moonshineEnabled) {
        sourceSets.getByName("main").java.srcDir("src/moonshine/kotlin")
        sourceSets.getByName("test").java.srcDir("src/moonshineTest/kotlin")
        sourceSets.getByName("androidTest").java.srcDir("src/moonshineAndroidTest/kotlin")
    }

    if (liteRtLmEnabled) {
        sourceSets.getByName("main").java.srcDir("src/litertlm/kotlin")
        sourceSets.getByName("androidTest").java.srcDir("src/litertlmAndroidTest/kotlin")
    }

    if (revisionEnabled) {
        externalNativeBuild {
            cmake {
                path = file("src/xasr/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    }

    if (nativeEnabled) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
        defaultConfig {
            externalNativeBuild {
                cmake {
                    // llama.cpp's C++ runtime is shared; one STL across llama, common and the JNI library.
                    arguments += "-DANDROID_STL=c++_shared"
                    cppFlags += "-std=c++17 -O2"
                }
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        if (liteRtLmEnabled) {
            // litertlm-android is published with Kotlin 2.4 metadata while this project is on Kotlin 2.2.
            // The JVM ABI is stable; the flag is scoped to the opt-in module so a version bump can remove it.
            freeCompilerArgs.add("-Xskip-metadata-version-check")
        }
    }
}

dependencies {
    api(project(":core"))
    api(project(":pipeline"))
    // Sherpa links ORT statically on arm64. Specialist LID and separation also need the ORT Java/JNI pair.
    implementation(libs.sherpa.onnx)
    // NPU-capable offline stages (ADR-0019). Pinned: 2.3.0 splits the GPU accelerator into litert-gpu.
    implementation(libs.litert)
    implementation(libs.kotlinx.coroutines.core)
    // ADR-0010 rung 1: real ML Kit GenAI summarisation on devices with AICore. Capability-checked and
    // zero-download; the transcript-only outcome is a real result when AICore is absent.
    implementation(libs.mlkit.genai.summarization)

    if (desertAntEnabled) {
        // Optional on-device SDKs (Voz final ASR, Who diarization). Added only with -Pkiku.desertant=true.
        implementation("ai.desertant:core:4.2.3")
        implementation("ai.desertant:voz:4.2.3")
        implementation("ai.desertant:who:4.2.3")
    }

    if (liteRtLmEnabled) {
        // LiteRT-LM runtime for the LFM3 text models (LFM3-1.7B, LFM3-Audio-2B); optional model download.
        implementation("com.google.ai.edge.litertlm:litertlm-android:0.18.1")
    }

    if (futoEnabled || xasrEnabled || specialistsEnabled) {
        // Keep Android Java/JNI and the real-graph desktop test at the same ORT version.
        implementation("com.microsoft.onnxruntime:onnxruntime-android:1.31.1")
        testImplementation("com.microsoft.onnxruntime:onnxruntime:1.31.1")
        implementation(libs.gson)
    }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    if (moonshineEnabled) {
        implementation("ai.moonshine:moonshine-voice:0.1.5")
        androidTestImplementation("ai.moonshine:moonshine-voice:0.1.5")
    }
}

// A release APK must contain libkiku_llm.so and its llama.cpp dependencies. Building one with
// -Pkiku.native=false would otherwise package a wrapper whose native methods cannot link, which is the
// exact failure this task exists to prevent.
tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }.configureEach {
    doFirst {
        if (providers.gradleProperty("kiku.offline").orNull == "speech") return@doFirst
        check(nativeEnabled) {
            "Release requires the real llama.cpp text runtime: run with -Pkiku.native=true and the " +
                "ml/llama.cpp submodule checked out."
        }
        check(file("llama.cpp/CMakeLists.txt").isFile) {
            "ml/llama.cpp is empty. Run: git submodule update --init ml/llama.cpp"
        }
    }
}
