// Pure Kotlin/JVM on purpose: the domain vocabulary has no Android dependency, so its tests run on any machine
// and in CI without an SDK or an emulator.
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
    testImplementation(libs.junit)
}

tasks.test { useJUnit() }
