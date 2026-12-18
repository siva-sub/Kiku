package com.kiku.pipeline.notes

import com.kiku.core.BulletKind

/** One section of a note template. The heading is data because `openoats/v1` requires a fixed order. */
data class NoteSection(val heading: String, val kind: BulletKind, val instruction: String)

/**
 * A note template is a system prompt plus an ordered section list (ADR-0016), not code.
 *
 * A template may add sections and restate their rules; it may not change the required sections' order or
 * license a rewrite of the transcript.
 */
data class NoteTemplate(
    val id: String,
    val name: String,
    val sections: List<NoteSection>,
    val systemPrompt: String
) {
    init {
        require(id.isNotBlank()) { "template id must not be blank" }
        require(name.isNotBlank()) { "template name must not be blank" }
        require(sections.isNotEmpty()) { "a template needs at least one section" }
        require(sections.map { it.heading }.distinct().size == sections.size) {
            "template '$id' has duplicate section headings"
        }
    }

    fun section(heading: String): NoteSection? = sections.firstOrNull { it.heading == heading }
}

/** The three built-in templates from ADR-0016. Custom templates are the same data shape. */
object NoteTemplates {

    val generic = NoteTemplate(
        id = "generic",
        name = "Generic",
        sections = listOf(
            NoteSection("Summary", BulletKind.FACT, "The decisions and facts that matter."),
            NoteSection("Action Items", BulletKind.ACTION, "One task per line, owner and due date when stated."),
            NoteSection("Decisions", BulletKind.DECISION, "Only decisions actually made.")
        ),
        systemPrompt = "Summarise this meeting for its reader. Prefer what was decided and what happens next."
    )

    val customerDiscovery = NoteTemplate(
        id = "customer-discovery",
        name = "Customer discovery",
        sections = listOf(
            NoteSection("Summary", BulletKind.FACT, "Who was spoken to and what the call was about."),
            NoteSection("What They Need", BulletKind.FACT, "The customer's problem in their own words."),
            NoteSection("Objections", BulletKind.QUESTION, "Concerns raised, as questions to resolve."),
            NoteSection("Action Items", BulletKind.ACTION, "One task per line."),
            NoteSection("Decisions", BulletKind.DECISION, "Only decisions actually made.")
        ),
        systemPrompt = "Summarise a customer conversation. Distinguish what they need from what we assumed."
    )

    val incident = NoteTemplate(
        id = "incident",
        name = "Incident",
        sections = listOf(
            NoteSection("Summary", BulletKind.FACT, "What happened and how it ended."),
            NoteSection("Timeline", BulletKind.FACT, "Events in the order they were described."),
            NoteSection("Impact", BulletKind.FACT, "Who and what were affected."),
            NoteSection("Root Cause Candidates", BulletKind.QUESTION, "Hypotheses, never stated as fact."),
            NoteSection("Action Items", BulletKind.ACTION, "One task per line.")
        ),
        systemPrompt = "Summarise an incident review without asserting a root cause the meeting did not establish."
    )

    val all: List<NoteTemplate> = listOf(generic, customerDiscovery, incident)

    fun byId(id: String): NoteTemplate? = all.firstOrNull { it.id == id }
}
