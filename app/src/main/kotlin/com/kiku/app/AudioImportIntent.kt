package com.kiku.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import androidx.core.content.IntentCompat

internal const val AUDIO_IMPORT_LIMIT = 20
private val audioType = Regex("audio/[a-z0-9.+_*-]+", RegexOption.IGNORE_CASE)

/** An exported activity must not trust the filter, a filesystem path, or arbitrary parcelled extras. */
internal fun Intent.audioUris(): List<Uri>? = runCatching {
    if (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    if (flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return null
    if (type?.substringBefore(';')?.trim()?.matches(audioType) != true) return null
    val files = when (action) {
        Intent.ACTION_SEND -> sharedStreams(multiple = false)
        Intent.ACTION_SEND_MULTIPLE -> sharedStreams(multiple = true)
        Intent.ACTION_VIEW -> listOfNotNull(data)
        else -> null
    }
    files?.validatedAudioFiles()
}.getOrNull()

/** Android often mirrors EXTRA_STREAM into ClipData for grants. Never merge conflicting representations. */
private fun Intent.sharedStreams(multiple: Boolean): List<Uri>? {
    val limit = if (multiple) AUDIO_IMPORT_LIMIT else 1
    val clips = clipData?.let { clip ->
        if (clip.itemCount !in 1..limit) return null
        List(clip.itemCount) { index -> clip.getItemAt(index).uri ?: return null }
    }
    val files = when {
        !hasExtra(Intent.EXTRA_STREAM) -> clips ?: listOfNotNull(data)
        multiple -> IntentCompat.getParcelableArrayListExtra(this, Intent.EXTRA_STREAM, Uri::class.java)
        else -> listOfNotNull(IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java))
    } ?: return null
    if (clips != null && files != clips) return null
    if (data != null && files.firstOrNull() != data) return null
    return files
}

/** Validate the entire selection before accepting any of it, and preserve picker order. */
internal fun List<Uri>.validatedAudioFiles(): List<Uri>? = takeIf {
    size in 1..AUDIO_IMPORT_LIMIT && size == toSet().size &&
        all { it.scheme == ContentResolver.SCHEME_CONTENT && !it.authority.isNullOrBlank() }
}?.toList()

/** Check Android's actual grant again at handoff: a sender's flags alone cannot grant access. */
internal fun Context.hasAudioGrant(uri: Uri): Boolean = checkUriPermission(
    uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION
) == PackageManager.PERMISSION_GRANTED
