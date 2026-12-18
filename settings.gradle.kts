pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // The vendored sherpa-onnx AAR (scripts/fetch-sherpa.sh). No JitPack: it cannot build the current
        // release, and a build that depends on someone else's CI is not a pin (ADR-0011).
        exclusiveContent {
            forRepository { maven { url = uri("${rootDir}/ml/libs/m2") } }
            filter { includeModule("com.k2fsa", "sherpa-onnx") }
        }
    }
}

rootProject.name = "Kiku"

// :core and :pipeline are pure Kotlin/JVM — no Android SDK, no emulator, so their tests run anywhere
// (CI, a laptop, a container). Only the two modules that actually touch the platform need the SDK.
include(":core")
include(":pipeline")

val hasAndroidSdk = System.getenv("ANDROID_HOME") != null ||
    System.getenv("ANDROID_SDK_ROOT") != null ||
    file("local.properties").exists()

if (hasAndroidSdk) {
    include(":ml")
    include(":app")
} else {
    logger.lifecycle("Kiku: no Android SDK found — :ml and :app are excluded. :core and :pipeline still build and test.")
}
