package com.kiku.core

/**
 * One model at one quantization — the unit the catalogue lists, gates on device fit and downloads
 * (ADR-0005). Two quantizations of the same model are two deliverables.
 *
 * Every field here is asserted by a test and traces to docs/research/on-device-models.md: [residentBytes],
 * [sha256] and [pinnedUrl] are what make a download content-addressed, and [licence] with [credit] is
 * what makes shipping it lawful (ADR-0012).
 */
data class Deliverable(
    val id: String,
    val displayName: String,
    val slot: SlotName,
    /** Pinned `/resolve/<revision-sha>/` URL. Never `/resolve/main/`: mutable, and silently breaks the checksum. */
    val pinnedUrl: String,
    /** Hugging Face LFS oid, which is the sha256 of the file content. */
    val sha256: String,
    /**
     * Bytes actually transferred, which for a compressed release archive (sherpa-onnx ships `.tar.bz2`) is
     * **not** what the model occupies once unpacked. Space checks use this number.
     */
    val downloadBytes: Long,
    /**
     * Bytes resident once installed and loaded. The fit budget uses this one (ADR-0005): an archive that
     * downloads 453 MB can still need 650 MB of RAM, and confusing the two under-states a live session by
     * nearly 200 MB (see docs/analysis/repo-review.md, finding C1).
     */
    val residentBytes: Long,
    val licence: Licence,
    /** Attribution a CC-BY deliverable must render in-app, beside its picker entry. Empty when not required. */
    val credit: String = "",
    /** Date the licence claim above was checked by a human. */
    val licenceCheckedOn: String,
    /**
     * SOC models this artefact was compiled for, when the vendor publishes per-SoC builds
     * (Tensor G5/G6, SM8x50, MT69xx). Empty means one artefact for every device.
     */
    val socTargets: List<String> = emptyList(),
    /** Added on desk research and not yet confirmed on the reference phone (ADR-0012/ADR-0005). */
    val experimental: Boolean = false,
    /** Where the speed and quality claims on this entry come from. Required, not optional. */
    val evidence: String
) {
    init {
        require(downloadBytes > 0) { "$id: downloadBytes must be a measured number, not a placeholder" }
        require(residentBytes > 0) { "$id: residentBytes must be a measured number, not a placeholder" }
        require(sha256.matches(Regex("[0-9a-f]{64}"))) { "$id: sha256 must be 64 lowercase hex characters" }
        require(isImmutablePin(pinnedUrl)) {
            "$id: pinnedUrl must pin a revision, never /resolve/main/ (ADR-0005)"
        }
    }

    private fun isImmutablePin(url: String): Boolean {
        if (url.contains("/resolve/main/")) return false
        if (url.contains("/resolve/")) return true
        // Moonshine's CDN publishes immutable dated quantization directories; the digest still gates the bytes.
        return url.startsWith("https://download.moonshine.ai/") &&
            (Regex("/quantized_[0-9_]+/").containsMatchIn(url) || url.contains("/diarization-community1/"))
    }

    /** Fast/Medium/Slow, read off size alone so the picker can warn before a download starts. */
    val speedLabel: SpeedLabel
        get() = when {
            residentBytes <= 1_500_000_000L -> SpeedLabel.FAST
            residentBytes <= 3_500_000_000L -> SpeedLabel.MEDIUM
            else -> SpeedLabel.SLOW
        }
}

/** The named position a deliverable fills. Exactly one deliverable fills a slot at a time (ADR-0005). */
enum class SlotName {
    LIVE_ASR, FINAL_ASR,
    /** Optional multilingual/dictation ASR (ADR-0020). Ships nothing until the feature exists. */
    MULTILINGUAL_ASR,
    DIARIZATION,
    /** Speaker voiceprints for identification (ADR-0021); shares the WeSpeaker model with DIARIZATION. */
    SPEAKER_EMBEDDING,
    EMBEDDING, NOTES, VAD,
    /** Post-ASR cleanup (ADR-0031): a restraint model that applies the correction the speaker made. */
    DICTATION
}

enum class SpeedLabel(val label: String) { FAST("Fast"), MEDIUM("Medium"), SLOW("Slow") }

/** The licence classes Kiku is willing to ship, from ADR-0012. */
enum class Licence(val shown: String) {
    APACHE_2("Apache-2.0"),
    MIT("MIT"),
    CC_BY_4("CC-BY-4.0"),
    CC_BY_SA_4("CC-BY-SA-4.0"),
    /** Restricted to private non-commercial offline previews, never the downloadable catalogue. */
    CC_BY_NC_4("CC-BY-NC-4.0"),
    /** Ships only after review; otherwise Experimental and off the default path. */
    OPENMDW_1_1("OpenMDW-1.1"),
    VOXNEXUS_COMMUNITY("VoxNexus ASR Community 1.0"),
    KROKO_COMMUNITY("Kroko Community Model License 2.1"),
    FUNASR_MODEL_1_1("FunASR Model License v1.1"),
    NVIDIA_NGC("NVIDIA NGC Terms of Use"),
    LFM1_0("LFM1.0")
}

/**
 * The RAM a deliverable must fit inside on this device (ADR-0005): its file size plus a fixed
 * resident-overhead estimate, against a fraction of total memory.
 *
 * [overheadBytes] is measured, never derived by parsing a file Kiku has not downloaded — that file is
 * exactly what does not exist at decision time.
 */
data class FitBudget(
    val totalMemBytes: Long,
    val percent: Int = 60,
    val overheadBytes: Long = 800L * 1024 * 1024
) {
    val availableBytes: Long get() = totalMemBytes * percent / 100

    fun fits(deliverable: Deliverable): Boolean =
        deliverable.residentBytes + overheadBytes <= availableBytes

    /** Why a deliverable is not offered. Shown to the reader; a hidden entry is a support ticket (ADR-0005). */
    fun reasonIfNotFits(deliverable: Deliverable): String? =
        if (fits(deliverable)) null
        else "${deliverable.displayName} needs about " +
            "${(deliverable.residentBytes + overheadBytes) / 1_000_000} MB of memory; " +
            "this device offers ${availableBytes / 1_000_000} MB."
}
