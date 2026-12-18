package com.kiku.pipeline.session

/** Scope transcript edits and undo/redo to their version, but keep the participant directory meeting-wide. */
internal class TranscriptTimeline(sessionId: String, events: List<SessionEvent>) {
    val original = "$sessionId-original"
    val branches = linkedMapOf(original to Branch(null))
    val roster = events.filterIsInstance<MeetingEditEvent>()
    // Once other versions can depend on a roster change, local undo must not mutate that shared identity.
    val frozenRoster = events.take(events.indexOfLast { it is TranscriptActivation } + 1)
        .filterIsInstance<MeetingEditEvent>().filter { it.participantId != null }.mapTo(hashSetOf()) { it.opId }
    var current = original
        private set

    class Branch(val seed: TranscriptActivation?) {
        val events = mutableListOf<SessionEvent>()
    }

    init {
        var branch = branches.getValue(current)
        for (event in events) {
            if (event is TranscriptActivation) {
                if (event.imported.isNotEmpty()) {
                    check(branches.size == 1)
                    event.imported.mapTo(branch.events) { SessionEvent.Heard(it) }
                }
                current = event.versionId
                if (event.model != null) {
                    check(current !in branches && event.lines.isNotEmpty()) { "Invalid transcript version" }
                    branches[current] = Branch(event)
                }
                branch = checkNotNull(branches[current]) { "Unknown transcript version" }
                event.lines.mapTo(branch.events) { SessionEvent.Heard(it) }
            } else branch.events += event
        }
    }
}

/** Undo records refer to immutable operation IDs, not line positions in the journal. */
internal class MeetingEditHistory(edits: List<MeetingEditEvent>) {
    val active = linkedSetOf<String>()
    val redo = ArrayDeque<String>()

    init {
        for (edit in edits) {
            val target = edit.targetOpId
            when (edit.kind) {
                MeetingEditKind.UNDO -> if (target != null && active.remove(target)) redo.addLast(target)
                MeetingEditKind.REDO -> if (target != null && redo.remove(target)) active.add(target)
                else -> {
                    active.add(edit.opId)
                    redo.clear()
                }
            }
        }
    }

    val operations = edits.filter {
        it.kind != MeetingEditKind.UNDO && it.kind != MeetingEditKind.REDO && it.opId in active
    }
}
