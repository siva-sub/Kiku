package com.kiku.app.ui.settings

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import com.kiku.app.models.runtime.ModelRuntimeCheckResult
import com.kiku.app.models.runtime.ModelRuntimeHealth
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietSecondaryButton

@Composable
fun ModelRuntimePanel(
    packId: String,
    result: ModelRuntimeCheckResult?,
    checking: Boolean,
    anotherCheck: Boolean,
    onCheck: () -> Unit,
    onCancel: () -> Unit
) {
    val colors = KikuTheme.colors
    Text(
        if (checking) "Checking file hashes, loading the runtime and validating its output…"
        else runtimeCheckLabel(result),
        color = if (result?.health == ModelRuntimeHealth.FAILED) colors.error else colors.inkMuted,
        fontSize = 12.sp,
        modifier = Modifier.testTag("runtime-status-$packId")
    )
    QuietSecondaryButton(
        when {
            checking -> "Cancel check"
            result?.health == ModelRuntimeHealth.FAILED -> "Retry runtime check"
            else -> "Check runtime"
        },
        if (checking) onCancel else onCheck, enabled = !anotherCheck,
        modifier = Modifier.testTag("runtime-check-$packId")
    )
}

fun runtimeCheckLabel(result: ModelRuntimeCheckResult?): String = when (result?.health) {
    null, ModelRuntimeHealth.DOWNLOADED -> "Runtime not checked. A downloaded file is not a successful model run."
    ModelRuntimeHealth.FILES_VERIFIED -> "SHA-256 verified; this runtime could not be exercised"
    ModelRuntimeHealth.LOADED_ONLY -> "Model loaded; audio inference has not been tested"
    ModelRuntimeHealth.INFERENCE_CHECKED -> "Inference check passed on a fixture; accuracy is not measured"
    ModelRuntimeHealth.FAILED -> "Runtime check failed: ${result.failure?.phase?.name} · ${result.failure?.code}"
}
