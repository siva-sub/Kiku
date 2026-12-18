package com.kiku.pipeline.model

import com.kiku.core.Deliverable
import com.kiku.core.Licence
import com.kiku.core.SlotName

/** Shared constructors for the pinned catalogue. Every URL names a revision, never `main` (ADR-0005). */
internal object CataloguePins {

    const val CHECKED_ON = "2026-10-25"
    const val EVIDENCE = "docs/research/model-catalogue-pins.md"

    fun deliverable(
        id: String,
        displayName: String,
        slot: SlotName,
        repo: String,
        revision: String,
        file: String,
        sha256: String,
        bytes: Long,
        licence: Licence,
        credit: String,
        evidence: String,
        experimental: Boolean = false
    ) = Deliverable(
        id = id,
        displayName = displayName,
        slot = slot,
        pinnedUrl = "https://huggingface.co/$repo/resolve/$revision/$file",
        sha256 = sha256,
        downloadBytes = bytes,
        residentBytes = bytes,
        licence = licence,
        credit = credit,
        licenceCheckedOn = CHECKED_ON,
        experimental = experimental,
        evidence = evidence
    )

    /** A second file in a pack; it inherits the pack's licence, credit and evidence rather than restating them. */
    fun sibling(
        id: String,
        displayName: String,
        source: Deliverable,
        url: String,
        sha256: String,
        bytes: Long
    ) = source.copy(
        id = id,
        displayName = displayName,
        pinnedUrl = url,
        sha256 = sha256,
        downloadBytes = bytes,
        residentBytes = bytes
    )

    fun tokens(
        id: String,
        slot: SlotName,
        repo: String,
        revision: String,
        bytes: Long,
        sha256: String,
        licence: Licence,
        credit: String,
        evidence: String
    ) = deliverable(
        id = id,
        displayName = "$id vocabulary",
        slot = slot,
        repo = repo,
        revision = revision,
        file = "tokens.txt",
        sha256 = sha256,
        bytes = bytes,
        licence = licence,
        credit = credit,
        evidence = evidence
    )

    fun singleFile(
        id: String,
        displayName: String,
        slot: SlotName,
        repo: String,
        revision: String,
        file: String,
        sha256: String,
        bytes: Long,
        licence: Licence,
        credit: String,
        evidence: String,
        residentBytes: Long = bytes
    ): Deliverable = deliverable(
        id, displayName, slot, repo, revision, file, sha256, bytes, licence, credit, evidence
    ).copy(residentBytes = residentBytes)
}
