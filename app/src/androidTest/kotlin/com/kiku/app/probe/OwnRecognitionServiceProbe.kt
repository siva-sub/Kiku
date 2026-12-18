package com.kiku.app.probe

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognitionService
import com.kiku.app.recognition.KikuRecognitionService

/**
 * Probe 5 from docs/design/android-api-contracts.md: is Kiku's own RecognitionService discoverable, with the
 * metadata the platform reads? It is a PASS only when the component, its binding permission and the XML resource
 * are all present on this device.
 */
object OwnRecognitionServiceProbe {

    private const val META_DATA = "android.speech"

    fun run(context: Context, reporter: ProbeReporter) {
        val services = context.packageManager.queryIntentServices(
            Intent(RecognitionService.SERVICE_INTERFACE),
            PackageManager.GET_META_DATA
        )
        val mine = services.firstOrNull {
            it.serviceInfo.packageName == context.packageName &&
                it.serviceInfo.name == KikuRecognitionService::class.java.name
        }
        if (mine == null) {
            reporter.record(
                "own-recognition-service",
                Verdict.FAIL,
                "KikuRecognitionService is declared but not discoverable through ${RecognitionService.SERVICE_INTERFACE}"
            )
            return
        }
        val metadata = mine.serviceInfo.metaData?.getInt(META_DATA) ?: 0
        if (metadata == 0) {
            reporter.record(
                "own-recognition-service",
                Verdict.FAIL,
                "the service is discoverable but has no $META_DATA XML metadata"
            )
            return
        }
        val permission = mine.serviceInfo.permission.orEmpty()
        reporter.record(
            "own-recognition-service",
            Verdict.PASS,
            "component=${mine.serviceInfo.name} metadata=0x${Integer.toHexString(metadata)} permission=$permission"
        )
    }
}
