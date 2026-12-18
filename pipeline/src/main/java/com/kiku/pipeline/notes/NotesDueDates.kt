package com.kiku.pipeline.notes

import com.kiku.core.Utterance
import java.time.LocalDate
import java.time.format.DateTimeParseException

/** Without a meeting-date anchor, relative deadlines remain in task text, never invented calendar dates. */
internal object NotesDueDates {
    private val iso = Regex("(?<![0-9])([0-9]{4}-[0-9]{2}-[0-9]{2})(?![0-9])")

    fun discussed(chunk: List<Utterance>): List<String> = validated(
        chunk.flatMap { utterance -> iso.findAll(utterance.displayText).map { it.value }.toList() }
    )

    fun validated(values: List<String>): List<String> = values.filter { value ->
        try {
            iso.matches(value) && LocalDate.parse(value).year in 1900..2200
        } catch (_: DateTimeParseException) {
            false
        }
    }.distinct().sorted()
}
