package com.kiku.app.probe

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Collects one machine-readable line per probe: `KIKU_PROBE|<name>|<verdict>|<detail>`.
 *
 * The line goes to logcat and to a file, because logcat buffers rotate and a probe run is something you read
 * once, days later, when deciding whether a captured behaviour was ever verified (ADR-0024).
 */
class ProbeReporter(private val appContext: Context) {

    private val lines = mutableListOf<String>()

    fun record(name: String, verdict: Verdict, detail: String) {
        val line = "KIKU_PROBE|$name|${verdict.name}|$detail"
        lines += line
        Log.i(TAG, line)
    }

    /** Append to `files/probe-results.txt`; returns what was written. */
    fun flush(): List<String> {
        if (lines.isEmpty()) return emptyList()
        File(appContext.filesDir, RESULT_FILE).appendText(lines.joinToString(separator = "\n", postfix = "\n"))
        return lines.toList()
    }

    companion object {
        const val TAG = "KikuProbe"
        const val RESULT_FILE = "probe-results.txt"
    }
}

/**
 * The vocabulary the script renders as a table.
 *
 * [PASS] means the documented behaviour was reproduced — including a refusal, when refusal is what the docs
 * promise. [FAIL] means the documentation was contradicted on this device. [NEEDS_TAP] is the honest category
 * for anything requiring a consent dialog; the script drives those steps.
 */
enum class Verdict { PASS, FAIL, SKIP, NEEDS_TAP }
