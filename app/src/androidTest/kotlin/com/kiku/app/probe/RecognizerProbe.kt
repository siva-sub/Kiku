package com.kiku.app.probe

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * What speech recognition does this device actually have, and is Kiku one of the providers?
 *
 * Answers the two questions that decide whether the platform recogniser can be a real backend in the model
 * gateway (ADR-0022) and whether Kiku's own `RecognitionService` is discoverable.
 */
object RecognizerProbe {

    fun run(appContext: Context, reporter: ProbeReporter) {
        val available = SpeechRecognizer.isRecognitionAvailable(appContext)
        val onDevice = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        } else {
            null
        }

        val services = appContext.packageManager
            .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), PackageManager.GET_META_DATA)
        val described = services.mapNotNull { info ->
            val service = info.serviceInfo ?: return@mapNotNull null
            val hasMetadata = service.metaData?.containsKey(META_DATA) == true
            "${service.packageName}/${service.name}${if (hasMetadata) " [meta]" else ""}"
        }

        reporter.record(
            "recognizer",
            if (available) Verdict.PASS else Verdict.FAIL,
            "available=$available onDevice=$onDevice installed=${described.size} " +
                "services=${described.joinToString(";").ifBlank { "none" }}"
        )

        val ours = described.filter { it.startsWith(appContext.packageName) }
        reporter.record(
            "own-recognition-service",
            if (ours.isNotEmpty()) Verdict.PASS else Verdict.SKIP,
            if (ours.isNotEmpty()) "found ${ours.joinToString(";")}"
            else "Kiku ships no RecognitionService yet"
        )
    }

    private const val META_DATA = "android.speech"
}
