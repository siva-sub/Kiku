package com.kiku.app.ui.sessions

import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel

/** Opening a meeting removes this destination. Keep the browsing choices for this activity only. */
internal class SessionLibraryChoices : ViewModel() {
    val range = mutableStateOf(SessionDateRange.ALL)
    val sort = mutableStateOf(SessionSort.NEWEST)
    val grouping = mutableStateOf(SessionGrouping.NONE)
    val tag = mutableStateOf<String?>(null)
}
