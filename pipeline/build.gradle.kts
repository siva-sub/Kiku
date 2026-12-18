// Pure Kotlin/JVM: every contract here (ASR slots, the surfacing gate, speaker matching, the deliverable store)
// is deliberately free of Android types so it can be tested without a phone. That is what makes the 30-odd
// tests in this module runnable in CI on every push.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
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
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.core)
    // OpenAI-compatible request/response JSON. Apache-2.0; the gateway is the only module that serialises
    // provider payloads, and no reflective model binding is used.
    implementation(libs.gson)

    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test { useJUnit() }
