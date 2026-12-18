package com.kiku.app.files

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/** SAF grants, local markdown indexing and explicit sharing. No document is sent anywhere automatically. */
class DocumentAccess(private val context: Context) {
    private val shares = ShareCache(context.cacheDir)

    internal fun pruneShares() = shares.prune()

    fun rememberRead(uri: Uri) {
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun rememberWrite(uri: Uri) {
        context.contentResolver.takePersistableUriPermission(uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    suspend fun readMeeting(uri: Uri): String = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
            val text = reader.readTextLimited(MAX_MEETING_BYTES)
            require("## Transcript" in text) { "The selected markdown has no Transcript section" }
            text
        } ?: error("The selected document is no longer readable")
    }

    suspend fun readKnowledge(folder: Uri, progress: (Int) -> Unit): Map<String, String> =
        withContext(Dispatchers.IO) {
            val result = linkedMapOf<String, String>()
            val pending = ArrayDeque<Pair<Uri, String>>()
            pending.add(documentRoot(folder) to "")
            var visited = 0
            while (pending.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                val (directory, prefix) = pending.removeFirst()
                for (child in children(folder, directory)) {
                    check(++visited <= MAX_KB_DOCUMENTS) { "Knowledge folder exceeds $MAX_KB_DOCUMENTS documents" }
                    if (child.mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        pending.add(child.uri to "$prefix${child.name}/")
                    } else if (child.name.endsWith(".md", true) || child.name.endsWith(".txt", true)) {
                        val text = context.contentResolver.openInputStream(child.uri)?.bufferedReader(Charsets.UTF_8)
                            ?.use { it.readTextLimited(MAX_KB_FILE_BYTES) }
                            ?: error("Cannot read $prefix${child.name}; folder permission may have been revoked")
                        result["$prefix${child.name}"] = text
                        progress(result.size)
                    }
                }
            }
            result
        }

    suspend fun mirror(
        folder: Uri, name: String, dateFolder: String?, write: (OutputStream) -> Unit
    ): Uri = withContext(Dispatchers.IO) {
        var directory = documentRoot(folder)
        if (!dateFolder.isNullOrBlank()) {
            require(dateFolder.matches(Regex("[0-9-]+"))) { "invalid export date folder" }
            directory = children(folder, directory).firstOrNull {
                it.name == dateFolder && it.mime == DocumentsContract.Document.MIME_TYPE_DIR
            }?.uri ?: requireNotNull(DocumentsContract.createDocument(context.contentResolver, directory,
                DocumentsContract.Document.MIME_TYPE_DIR, dateFolder)) { "Could not create export date folder" }
        }
        val temporary = requireNotNull(DocumentsContract.createDocument(context.contentResolver, directory,
            "text/markdown", ".$name-${System.nanoTime()}.part")) { "Could not create export document" }
        var published = false
        try {
            context.contentResolver.openFileDescriptor(temporary, "w")?.use { descriptor ->
                FileOutputStream(descriptor.fileDescriptor).use { output ->
                    write(output)
                    output.fd.sync()
                }
            } ?: error("Could not open export document")
            val result = DocumentsContract.renameDocument(context.contentResolver, temporary, name)
                ?: error("The selected provider cannot safely publish a completed file")
            published = true
            result
        } finally {
            if (!published) runCatching { DocumentsContract.deleteDocument(context.contentResolver, temporary) }
        }
    }

    /** ACTION_CREATE_DOCUMENT supplies a one-time write grant; do not retain it or fall back to sharing. */
    suspend fun saveAs(uri: Uri, write: (OutputStream) -> Unit) = withContext(Dispatchers.IO) {
        require(uri.scheme == "content") { "Select a document with the system picker" }
        val output = checkNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "Cannot open destination" }
        output.use(write)
    }

    suspend fun share(format: ExportFormat, write: (OutputStream) -> Unit) = withContext(Dispatchers.IO) {
        val target = shares.stage(format, write)
        var launched = false
        try {
            val intent = shareIntent(target, format)
            val chooser = Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            withContext(Dispatchers.Main.immediate) {
                context.startActivity(chooser)
                launched = true
            }
        } finally {
            if (!launched) target.delete()
        }
    }

    internal fun shareIntent(target: File, format: ExportFormat): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", target, format.fileName)
        return Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData(format.fileName, arrayOf(format.mimeType), ClipData.Item(uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private data class Child(val uri: Uri, val name: String, val mime: String)

    private fun children(tree: Uri, parent: Uri): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        return context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
            buildList { while (cursor.moveToNext()) add(child(tree, cursor)) }
        } ?: error("The selected folder is unavailable")
    }

    private fun child(tree: Uri, cursor: Cursor): Child = Child(
        DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)),
        cursor.getString(1), cursor.getString(2)
    )

    private fun documentRoot(tree: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun java.io.Reader.readTextLimited(limit: Int): String {
        val output = StringBuilder()
        val buffer = CharArray(8192)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            check(output.length + count <= limit) { "A document exceeds the supported $limit character limit" }
            output.append(buffer, 0, count)
        }
        return output.toString()
    }

    companion object {
        fun publicMarkdown(content: String): String {
            val lines = content.removePrefix("\uFEFF").lines()
            val first = lines.indexOfFirst { it.isNotBlank() }
            if (first < 0 || lines[first].trim() != "---") return content
            val close = (first + 1 until lines.size).firstOrNull { lines[it].trim() == "---" }
            checkNotNull(close) { "The meeting metadata is incomplete" }
            return lines.filterIndexed { index, line ->
                index !in (first + 1 until close) || !line.trimStart().startsWith("x_kiku_")
            }.joinToString("\n")
        }
        private const val MAX_MEETING_BYTES = 16 * 1024 * 1024
        private const val MAX_KB_FILE_BYTES = 1024 * 1024
        private const val MAX_KB_DOCUMENTS = 10_000
    }
}
