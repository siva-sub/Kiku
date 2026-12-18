plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.detekt)
}

// One detekt run over every module's main sources. Applied at the root (Yomu's wiring) so CI has a single
// command: `./gradlew detekt`. A baseline is committed, so a new finding fails and an old one is a ledger line.
detekt {
    buildUponDefaultConfig = true
    config.setFrom(files("config/detekt/detekt.yml"))
    baseline = file("config/detekt/baseline.xml")
    source.setFrom(
        files(
            "core/src/main/kotlin", "core/src/main/java",
            "pipeline/src/main/kotlin", "pipeline/src/main/java",
            "ml/src/main/kotlin", "ml/src/main/java",
            "app/src/main/kotlin", "app/src/main/java"
        )
    )
}

tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
    jvmTarget = "17"
    reports { html.required.set(true); xml.required.set(true); sarif.required.set(false) }
}
