package com.kiku.app.ui.setup

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.components.QuietToggleRow

/** Bundled, optional and entirely offline. Review the exact notice even without a browser. */
@Composable
internal fun KrokoChoice(snapshot: AppSnapshot, onChange: (Boolean) -> Unit) {
    var review by remember { mutableStateOf(false) }
    QuietToggleRow(
        label = "Refine English with Kroko XL",
        detail = "VoxNexus handles live English. Banafo’s Kroko XL can check clear English turns " +
            "afterward on this device. Speech recognition by Kroko.ai.",
        checked = snapshot.krokoEnabled,
        onCheckedChange = { if (it) review = true else onChange(false) },
        enabled = snapshot.liveSessionId == null, modifier = Modifier.testTag("kroko-choice")
    )
    if (review) {
        val assets = LocalContext.current.assets
        val terms = remember(assets) { assets.open("kroko-license.txt").bufferedReader().use { it.readText() } }
        AlertDialog(
            onDismissRequest = { review = false },
            title = { Text("Kroko XL English") },
            text = {
                Text(terms, fontSize = 14.sp, modifier = Modifier.heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                TextButton(onClick = { review = false; onChange(true) }) { Text("Accept 2.1 & enable") }
            },
            dismissButton = { TextButton(onClick = { review = false }) { Text("Not now") } }
        )
    }
}
