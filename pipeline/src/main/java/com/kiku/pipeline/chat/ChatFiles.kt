package com.kiku.pipeline.chat

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

/**
 * Archiving atomically changes the journal name, not a record inside its bounded replay. Thus even an
 * older reader or a truncated scan cannot load an archived journal. Drafts never enter a journal at all.
 * The owning ChatStore serializes access, including metadata changes, against journal mutations.
 */
internal class ChatFiles(private val root: File) {
    fun active(id: String) = file(id, "jsonl")
    private fun archiveFile(id: String) = file(id, "archived")
    private fun titleFile(id: String) = file(id, "title")
    private fun tagsFile(id: String) = file(id, "tags")
    private fun draftFile(id: String?) = if (id == null) File(root, ".new.draft") else file(id, "draft")

    fun exists(id: String) = active(id).exists() || archiveFile(id).exists()
    fun isActive(id: String) = active(id).regular() && !archiveFile(id).exists()

    fun journals(archived: Boolean): List<File> {
        val extension = if (archived) "archived" else "jsonl"
        return root.listFiles { file ->
            file.extension == extension && ID.matches(file.nameWithoutExtension) && file.regular() &&
                (archived || !archiveFile(file.nameWithoutExtension).exists())
        }.orEmpty().toList()
    }

    fun setArchived(id: String, archive: Boolean): Boolean {
        val source = if (archive) active(id) else archiveFile(id)
        val target = if (archive) archiveFile(id) else active(id)
        if (!source.exists() && target.regular()) return true
        return move(source, target)
    }

    fun attachDraft(id: String): Boolean = isActive(id) && move(draftFile(null), draftFile(id))

    private fun move(source: File, target: File): Boolean {
        if (!source.regular() || target.exists() || Files.isSymbolicLink(target.toPath())) return false
        return runCatching { Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE) }.isSuccess
    }

    fun delete(id: String): Boolean {
        val journal = if (active(id).exists()) active(id) else archiveFile(id)
        val extras = listOf(draftFile(id), titleFile(id), tagsFile(id))
        return journal.regular() && extras.all { it.remove() } && journal.delete()
    }

    fun title(id: String): String? = titleFile(id).takeIf { it.regular() }?.readText()

    /** An empty override is deliberate; a missing file means keep deriving tags from questions. */
    fun tags(id: String): List<String>? = tagsFile(id).takeIf { it.regular() }?.readLines()

    fun rename(id: String, title: String) = exists(id) && replace(titleFile(id), title)

    fun setTags(id: String, tags: List<String>) = exists(id) && replace(tagsFile(id), tags.joinToString("\n"))

    fun draft(id: String?): String = if (id != null && !isActive(id)) "" else
        draftFile(id).takeIf { it.regular() }?.readText().orEmpty()

    fun saveDraft(id: String?, text: String): Boolean {
        if (id != null && !isActive(id)) return false
        val target = draftFile(id)
        return if (text.isEmpty()) target.remove() else replace(target, text)
    }

    fun replace(target: File, text: String): Boolean = runCatching {
        check(!Files.isSymbolicLink(target.toPath()))
        check(root.isDirectory || root.mkdirs())
        // A new temp file cannot be a symlink redirecting the first write.
        val tmp = Files.createTempFile(root.toPath(), ".", ".tmp")
        try {
            FileOutputStream(tmp.toFile()).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            Files.move(tmp, target.toPath(), ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }.isSuccess

    private fun file(id: String, extension: String): File {
        require(ID.matches(id)) { "invalid conversation id" }
        return File(root, "$id.$extension")
    }

    private fun File.regular() = isFile && !Files.isSymbolicLink(toPath())
    private fun File.remove() = !Files.isSymbolicLink(toPath()) && (!exists() || delete())

    private companion object {
        val ID = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,80}")
    }
}
