package com.kiku.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.R
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietIconAction
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.QuietTextField
import com.kiku.pipeline.gateway.OpenCodeModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

internal enum class OpenCodeTab(val label: String) { GO("Go"), FREE("Free") }

internal class OpenCodeListings(val go: List<OpenCodeModel>, val standard: List<OpenCodeModel>) {
    fun visible(tab: OpenCodeTab, search: String): List<OpenCodeModel> {
        val models = when (tab) {
            OpenCodeTab.GO -> go
            // A shared ID can have different routes and data policies in the two catalogs.
            OpenCodeTab.FREE -> (standard + go).filter { it.free }
        }
        val term = search.trim()
        return models.filter { it.name.contains(term, ignoreCase = true) || it.id.contains(term, ignoreCase = true) }
    }
}

/** The public catalogs need no credentials. A failed source must not hide models from the other one. */
internal suspend fun loadOpenCodeListings(load: (Boolean) -> List<OpenCodeModel>): OpenCodeListings =
    withContext(Dispatchers.IO) {
        fun available(go: Boolean) = try {
            load(go)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        val go = async { available(true) }
        val standard = available(false)
        OpenCodeListings(go.await(), standard)
    }

@Composable
internal fun OpenCodeBrowser(
    load: (Boolean) -> List<OpenCodeModel>,
    onSelect: (OpenCodeModel) -> Unit,
    onDismiss: () -> Unit
) {
    var tab by remember { mutableStateOf(OpenCodeTab.GO) }
    var query by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var listings by remember(refresh) { mutableStateOf<OpenCodeListings?>(null) }
    LaunchedEffect(refresh) { listings = loadOpenCodeListings(load) }

    val colors = KikuTheme.colors
    QuietSheet(title = "OpenCode models", onDismiss = onDismiss, expanded = true) {
        Text("Browsing sends no API key or meeting text. Using a model requires an API key.",
            color = colors.inkMuted, fontSize = 13.sp)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
            OpenCodeTab.entries.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = tab == option, onClick = { tab = option },
                    shape = SegmentedButtonDefaults.itemShape(index, OpenCodeTab.entries.size),
                    modifier = Modifier.heightIn(min = KikuSpacing.minTarget).testTag("opencode-${option.name}")
                ) { Text(option.label) }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            QuietTextField(query, { query = it }, label = "Search by name or model ID",
                modifier = Modifier.weight(1f).testTag("opencode-search"))
            if (query.isNotEmpty()) QuietIconAction("Clear search", { query = "" }, icon = R.drawable.ic_close)
        }
        Text(
            "Go may require a paid plan. Free means zero listed text token prices. It doesn’t guarantee privacy " +
                "or access. Standard free chat is only available inside OpenCode, not Kiku.",
            color = colors.warn, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp)
        )
        val current = listings
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (current == null) "Loading models…" else "${tab.label} models",
                color = colors.ink, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            QuietTextAction("Refresh", { refresh++ }, Modifier.testTag("opencode-refresh"), enabled = current != null)
        }
        if (current != null) OpenCodeResults(current, tab, query, onSelect)
    }
}

@Composable
private fun OpenCodeResults(
    listings: OpenCodeListings, tab: OpenCodeTab, query: String, onSelect: (OpenCodeModel) -> Unit
) {
    val colors = KikuTheme.colors
    val unavailable = when {
        listings.go.isEmpty() && listings.standard.isEmpty() -> "OpenCode catalogs unavailable. Try Refresh."
        tab == OpenCodeTab.GO && listings.go.isEmpty() -> "Go catalog unavailable. Try Free or refresh."
        listings.go.isEmpty() -> "Go catalog unavailable. Showing Standard only."
        tab == OpenCodeTab.FREE && listings.standard.isEmpty() -> "Standard catalog unavailable. Showing Go only."
        else -> null
    }
    if (unavailable != null) Text(unavailable, color = colors.warn, modifier = Modifier.testTag("opencode-unavailable"))
    val models = listings.visible(tab, query)
    if (models.isEmpty() && unavailable == null) {
        Text(if (query.isBlank()) "No free models listed." else "No matching models.", color = colors.inkMuted)
    }
    models.forEach { model -> OpenCodeModelCard(model) { onSelect(model) } }
}

@Composable
private fun OpenCodeModelCard(model: OpenCodeModel, onSelect: () -> Unit) {
    val colors = KikuTheme.colors
    val source = if (model.go) "Go" else "Standard"
    val price = if (model.free) "Free tokens" else "Paid plan or usage fees may apply"
    val training = when (model.training) {
        true -> "yes (may use your data)"
        false -> "no (reported)"
        null -> "unknown"
    }
    val regions = if (model.limitedRegions) " · Limited regions" else ""
    SettingsCard(
        modifier = Modifier.padding(top = 12.dp).semantics(mergeDescendants = true) { }
            .testTag("opencode-${source.lowercase()}-${model.id}"),
        onClick = if (model.go) onSelect else null
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(model.name, color = colors.ink, style = MaterialTheme.typography.titleMedium)
            if (model.id != model.name) Text(model.id, color = colors.inkMuted, fontSize = 13.sp)
            Text("$source · $price", color = colors.info, fontSize = 13.sp)
            ModelDetail(model.features())
            Text("Training: $training$regions", fontSize = 13.sp,
                color = if (model.training == true || model.limitedRegions) colors.warn else colors.inkMuted)
        }
    }
}
