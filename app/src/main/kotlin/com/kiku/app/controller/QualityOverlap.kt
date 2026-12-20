package com.kiku.app.controller

import android.content.Context
import com.kiku.app.BuildConfig
import com.kiku.app.models.QualityAsset
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Private research option. Only augment the guarded local two-talker replay, never live capture. */
internal object QualityOverlap {
    private const val KEY = "fla-research"
    private val model = QualityAsset("flatsepreformer", 57_949_408L,
        "56acd7813ac1c4bb9b3cfb3ebddb7c2755a0fc10a9afb2d302441b4087b992ff")

    private fun prefs(context: Context) = context.getSharedPreferences("overlap-quality", Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = BuildConfig.AUDIO_QUALITY && prefs(context).getBoolean(KEY, false)

    fun select(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY, enabled).apply()
    }

    suspend fun open(context: Context, fast: File?, warn: (String) -> Unit): File? {
        if (fast == null || !enabled(context)) return null
        return withContext(Dispatchers.IO) {
            try {
                model.materialize(File(context.noBackupFilesDir, "separation")) {
                    context.assets.open("environment/flatsepreformer.onnx")
                }
            } catch (_: IOException) {
                warn("Could not open FLA. Using fast separation.")
                null
            } catch (_: IllegalStateException) {
                warn("FLA verification failed. Using fast separation.")
                null
            }
        }
    }
}
