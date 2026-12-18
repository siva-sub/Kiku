package com.kiku.app.controller

import com.kiku.pipeline.model.FailureCode
import com.kiku.pipeline.model.PackState

/**
 * The model row state the UI is allowed to draw.
 *
 * [com.kiku.pipeline.model.PackState] is a data model, so its `toString()` names constructor arguments.
 * Projecting it once here keeps every sentence in the UI deliberate and keeps a future state change a
 * compile error instead of an unexpected line on screen.
 */
sealed interface ModelUiState {
    data object NotDownloaded : ModelUiState

    data class Downloading(
        val artifactId: String,
        val fileIndex: Int,
        val fileCount: Int,
        val bytes: Long,
        val totalBytes: Long,
        /** Instantaneous transfer rate reported by the store; zero while connecting or stalled. */
        val bytesPerSecond: Long = 0
    ) : ModelUiState

    data object Verifying : ModelUiState

    data class Installed(val bytes: Long) : ModelUiState

    data class Partial(val missingCount: Int, val installedCount: Int) : ModelUiState

    data class Corrupt(val artifactId: String, val quarantined: Boolean) : ModelUiState

    data class Failed(val code: String, val retryable: Boolean) : ModelUiState

    data object Cancelled : ModelUiState

    /** A retry is offered only for a state that says retrying is meaningful. */
    val canRetry: Boolean
        get() = when (this) {
            NotDownloaded, Cancelled -> true
            is Failed -> retryable
            else -> false
        }

    /** Download progress as a fraction, or null when the state has no measurable transfer. */
    val progressFraction: Double?
        get() = when (this) {
            is Downloading ->
                if (totalBytes <= 0L) 0.0 else (bytes.toDouble() / totalBytes).coerceIn(0.0, 1.0)
            else -> null
        }

    companion object {
        fun from(state: PackState): ModelUiState = when (state) {
            PackState.Absent -> NotDownloaded
            is PackState.Downloading -> Downloading(
                artifactId = state.artifactId,
                fileIndex = state.fileIndex,
                fileCount = state.fileCount,
                bytes = state.bytes,
                totalBytes = state.totalBytes,
                bytesPerSecond = state.bytesPerSecond
            )
            PackState.Verifying -> Verifying
            is PackState.Installed -> Installed(state.bytes)
            is PackState.Partial -> Partial(state.missing.size, state.installed.size)
            is PackState.Corrupt -> Corrupt(state.artifactId, state.quarantinePath != null)
            is PackState.Failed -> Failed(codeName(state.code), state.retryable)
            PackState.Cancelled -> Cancelled
        }

        private fun codeName(code: FailureCode): String = code.name.lowercase()
    }
}

/** One sentence per state; the byte counter names the real transfer instead of a constructor string. */
fun ModelUiState.summary(): String = when (this) {
    ModelUiState.NotDownloaded -> "Not downloaded"
    is ModelUiState.Downloading ->
        "Downloading $fileIndex of $fileCount · $bytes of $totalBytes bytes"
    ModelUiState.Verifying -> "Checking the download against its sha256"
    is ModelUiState.Installed -> "Downloaded and digest-checked"
    is ModelUiState.Partial -> "Incomplete: $missingCount of ${missingCount + installedCount} files missing"
    is ModelUiState.Corrupt ->
        "Digest did not match for $artifactId" + if (quarantined) "; the bad copy is quarantined" else ""
    is ModelUiState.Failed ->
        "Failed (${code})" + if (retryable) "; a retry is safe" else "; this device cannot run it"
    ModelUiState.Cancelled -> "Download cancelled"
}

/** Storage the catalogue occupies, including the quarantined bytes a reader cannot otherwise see. */
data class ModelStorageSummary(
    val installedBytes: Long,
    val quarantinedBytes: Long,
    val freeBytes: Long,
    val installedFiles: Int
)
