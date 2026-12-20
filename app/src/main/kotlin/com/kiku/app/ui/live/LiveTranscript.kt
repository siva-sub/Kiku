package com.kiku.app.ui.live

import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.LocalReduceMotion
import com.kiku.core.Utterance
import kotlinx.coroutines.launch

/**
 * The transcript is the scrolling surface and the reader's finger always wins. Programmatic scroll must not
 * stop following, so only drag state is treated as a reader scroll; the pill restores following explicitly.
 */
@Composable
fun LiveTranscript(snapshot: AppSnapshot, onSpeakerClick: (Utterance) -> Unit) {
    val groups = remember(snapshot.transcript) { liveBlocks(snapshot.transcript).asReversed() }
    val pending = snapshot.pendingSpeech.asReversed()
    val showInputs = snapshot.showSpeechInputs
    val drafts = snapshot.liveDrafts(showInputs)
    val hasDraft = drafts.isNotEmpty() || pending.isNotEmpty()
    if (groups.isEmpty() && !hasDraft) {
        EmptyTranscript(snapshot)
        return
    }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val reduced = LocalReduceMotion.current
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    var following by remember(snapshot.liveSessionId) { mutableStateOf(true) }
    LaunchedEffect(dragged, listState.canScrollBackward) {
        if (dragged) following = false
        else if (!listState.canScrollBackward) following = true
    }
    // Index zero is the bottom, so a lengthening draft never pushes the newest words off-screen.
    LaunchedEffect(groups.firstOrNull()?.lines?.last()?.id, pending.firstOrNull()?.id, drafts.size, following) {
        if (following && !dragged) listState.scrollToItem(0)
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            reverseLayout = true, state = listState,
            modifier = Modifier.fillMaxSize().testTag("live-transcript"),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
        ) {
            draftRows(drafts, snapshot.importingAudio)
            itemsIndexed(pending, key = { _, step -> "pending:${step.id}" }) { _, step ->
                PendingTurn(step, showInputs)
            }
            itemsIndexed(groups, key = { _, group -> "turn:${group.lines.first().id}" }) { index, block ->
                if (block.concurrent) ConcurrentTurns(block.lines, showInputs, onSpeakerClick)
                else LiveGroup(block.lines, latest = !hasDraft && index == 0, showInputs, onSpeakerClick)
            }
        }
        if (!following && listState.canScrollBackward) {
            JumpToLive(onClick = {
                scope.launch {
                    if (reduced) listState.scrollToItem(0) else listState.animateScrollToItem(0)
                    following = true
                }
            }, modifier = Modifier.align(Alignment.BottomCenter))
        }
    }
}

private fun LazyListScope.draftRows(drafts: List<LiveDraft>, file: Boolean) {
    for (draft in drafts) {
        item(key = "draft:${draft.stream}") {
            key(draft.id) { DraftLine(draft.text, draft.stream, file) }
        }
    }
}

@Composable
private fun EmptyTranscript(snapshot: AppSnapshot) {
    if (snapshot.speechQueued) return
    if (snapshot.importingAudio) {
        Text("Text will appear here as the file is transcribed. You can switch apps.",
            color = KikuTheme.colors.inkMuted, modifier = Modifier.padding(24.dp))
    } else EmptyLive(snapshot.elapsedMs)
}

@Composable
private fun EmptyLive(elapsedMs: Long) {
    val colors = KikuTheme.colors
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            if (elapsedMs > 20_000) "No words yet — check input levels" else "Listening for the first voice",
            color = if (elapsedMs > 20_000) colors.warn else colors.ink,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "Live text can lag behind the audio. A draft can change until the speaker finishes.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
    }
}

@Composable
private fun JumpToLive(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(onClick = onClick, modifier = modifier.padding(bottom = 12.dp).testTag("jump-to-live")) {
        Text("Jump to live")
    }
}
