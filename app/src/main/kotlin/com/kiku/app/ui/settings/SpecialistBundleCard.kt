package com.kiku.app.ui.settings

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kiku.app.specialists.SpecialistStore
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton

@Composable
private fun TextEngineChoices(store: SpecialistStore) {
    var attune by remember { mutableStateOf(store.useAttune) }
    var chat by remember { mutableStateOf(store.attuneForChat) }
    Text("Installed · 7.43 GB. Review one cleanup tool at a time from a saved meeting.",
        color = KikuTheme.colors.ink)
    Text("Attune E4B scored higher on our chat checks. Qwen3.5 0.8B uses less memory.",
        color = KikuTheme.colors.inkMuted)
    com.kiku.app.ui.components.QuietToggleRow("Attune for notes", attune, {
        attune = it
        store.useAttune = it
    }, detail = if (attune) "Detailed notes · 5.16 GB model" else "Standard notes · Qwen3.5")
    com.kiku.app.ui.components.QuietToggleRow("Attune for chat", chat, {
        chat = it
        store.attuneForChat = it
    }, detail = if (chat) "Quality · 5.16 GB model" else "Lightweight · Qwen3.5")
}

@Composable
internal fun SpecialistBundleCard() {
    val app = LocalContext.current.applicationContext
    val store = remember(app) { SpecialistStore(app) }
    val state by store.state.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) result.data?.data?.let(store::importBundle)
    }
    SettingsCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Offline specialists", style = MaterialTheme.typography.titleMedium, color = KikuTheme.colors.ink)
            Text("Spokenly · Horizon · Lectio with Qwen3.5 · Attune · Gemma 4 E4B",
                style = MaterialTheme.typography.bodySmall, color = KikuTheme.colors.inkMuted)
            val percent = state.percent
            when {
                percent != null -> {
                    Text("Verifying models · $percent%", color = KikuTheme.colors.ink)
                    LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                    QuietSecondaryButton("Cancel import", store::cancelImport)
                }
                state.installed -> {
                    TextEngineChoices(store)
                }
                else -> {
                    Text("Choose the original Kiku ZIP, not the APK. Keep Kiku open and leave 7.5 GB free.",
                        style = MaterialTheme.typography.bodyMedium, color = KikuTheme.colors.inkMuted)
                    QuietPrimaryButton("Import Kiku ZIP", {
                        picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                            type = "*/*"
                        })
                    })
                }
            }
            state.message?.let { Text(it, color = KikuTheme.colors.error) }
        }
    }
    Spacer(Modifier.height(12.dp))
}
