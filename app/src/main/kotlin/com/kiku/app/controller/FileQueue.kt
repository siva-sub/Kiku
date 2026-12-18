package com.kiku.app.controller

/** Single consumer. Admission and close share a lock; an append cannot get stranded behind a closed worker. */
internal class FileQueue<T : Any>(private val limit: Int = 20) {
    private val waiting = ArrayDeque<T>()
    private var current: T? = null
    private var closed = false
    var position = 0
        private set
    val remaining: Int @Synchronized get() = waiting.size

    @Synchronized fun add(items: List<T>, handoff: () -> Unit = {}): Boolean {
        if (closed || items.isEmpty() || items.size > limit - waiting.size || items.distinct().size != items.size ||
            items.any { it == current || it in waiting }) return false
        handoff() // A rejected foreground start or revoked grant queues none of the new files.
        waiting.addAll(items)
        return true
    }

    @Synchronized fun next(): T? {
        current = waiting.removeFirstOrNull()
        if (current == null) closed = true else position++
        return current
    }

    @Synchronized fun stop() {
        closed = true
        waiting.clear()
    }
}
