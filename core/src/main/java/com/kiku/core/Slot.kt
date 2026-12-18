package com.kiku.core

/** A slot's readiness, surfaced verbatim so a failure names its cause rather than "error" (ADR-0005). */
sealed interface SlotStatus {
    data object Ready : SlotStatus
    data class NeedsDownload(val deliverableId: String, val prompt: String) : SlotStatus
    data class Downloading(val progress: Double) : SlotStatus
    data class Error(val reason: String, val code: String) : SlotStatus
}

/** A device-provided resource that must be discovered at runtime, e.g. AICore (ADR-0010). */
sealed interface DeviceCapability {
    data object Available : DeviceCapability
    data class Unavailable(val reason: String) : DeviceCapability
}
