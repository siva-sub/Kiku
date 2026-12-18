package com.kiku.ml.npu

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.system.Os
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.NpuCompatibilityChecker
import java.io.File
import java.security.MessageDigest

/**
 * The Qualcomm HTP (Hexagon NPU) path of LiteRT: whether this phone and this APK can try it, why not when
 * they cannot, and where its hash-keyed JIT cache lives (ADR-0019, following eg2's `Npu.kt`).
 *
 * Nothing here compiles a graph or claims an accelerator. The offline stage asks [unavailable] before an
 * attempt, and reports a run as NPU only when [RunEvidence] carries the LiteRT log line that says the dispatch
 * delegate took the graph. Vendor libraries are fetched at build time, never committed.
 */
object Npu {

    /** The SoCs LiteRT 2.2.0 lists for Qualcomm and their Hexagon version. */
    private val HEXAGON = mapOf("SM8550" to "V73", "SM8650" to "V75", "SM8750" to "V79", "SM8850" to "V81")

    /** LiteRT's dispatch and JIT compiler plugin, then QNN's; the last three are JIT compiler plugins. */
    private val COMMON = listOf(
        "libLiteRtDispatch_Qualcomm.so",
        "libLiteRtCompilerPlugin_Qualcomm.so",
        "libQnnHtp.so",
        "libQnnSystem.so",
        "libQnnHtpPrepare.so",
        "libQnnIr.so",
        "libQnnSaver.so"
    )

    fun soc(): String =
        if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}"
        else "unknown (Android ${Build.VERSION.RELEASE})"

    /** This phone's Hexagon version, or null when LiteRT has no Qualcomm NPU path for its SoC. */
    fun hexagon(): String? {
        if (Build.VERSION.SDK_INT < 31) return null
        val version = HEXAGON[Build.SOC_MODEL] ?: return null
        return version.takeIf {
            runCatching { NpuCompatibilityChecker.Qualcomm.isDeviceSupported() }.getOrDefault(false)
        }
    }

    fun requiredLibraries(hexagon: String): List<String> =
        COMMON + listOf("libQnnHtp${hexagon}Stub.so", "libQnnHtp${hexagon}Skel.so")

    /** True when every library this phone's NPU path loads is extracted in the app's native lib directory. */
    fun packaged(context: Context): Boolean {
        val hexagon = hexagon() ?: return false
        val directory = File(context.applicationInfo.nativeLibraryDir)
        return requiredLibraries(hexagon).all { File(directory, it).isFile }
    }

    /** Null when the NPU can be attempted; otherwise the sentence shown to the reader. */
    fun unavailable(context: Context): String? {
        val hexagon = hexagon()
            ?: return "LiteRT has no NPU path for this phone's chip (${soc()}); it lists Qualcomm " +
                HEXAGON.keys.joinToString(", ") + "."
        val directory = File(context.applicationInfo.nativeLibraryDir)
        val missing = requiredLibraries(hexagon).filterNot { File(directory, it).isFile }
        if (missing.isEmpty()) return null
        return "This build does not carry the Qualcomm NPU libraries for Hexagon $hexagon " +
            "(missing ${missing.size}: ${missing.joinToString(", ")})."
    }

    /** LiteRT's JIT cache root; a ContextWrapper points LiteRT's cache here so it cannot mix with app cache. */
    fun cacheRoot(context: Context): File = File(context.cacheDir, "npu_jit")

    fun cacheContext(context: Context): Context {
        val root = cacheRoot(context).apply { mkdirs() }
        return object : ContextWrapper(context) {
            override fun getCacheDir(): File = root
        }
    }

    private fun linkDir(context: Context): File = File(context.cacheDir, "npu_models")

    /** What [prepare] found: the path LiteRT compiles and where its hash-keyed cache entry lives. */
    class Prepared(
        val file: File,
        val path: File,
        val sha256: String,
        val sha256Ms: Double,
        val cacheDir: File,
        val cachedBefore: Boolean,
        val note: String?,
        val plainCacheDir: File
    ) {
        val sha12: String get() = sha256.take(12)

        fun dirsWithGraph(): List<File> =
            listOf(cacheDir, plainCacheDir).distinct().filter { holdsGraph(it) }
    }

    /**
     * Gets [file] ready for an NPU compile: its SHA-256, a link named `<stem>-<sha256[0:12]>.tflite` so LiteRT's
     * cache directory carries the bytes' identity, and removal of entries for earlier contents of the same name.
     */
    fun prepare(context: Context, file: File): Prepared {
        val links = linkDir(context).apply { mkdirs() }
        val started = System.nanoTime()
        val sha = sha256Cached(file, File(links, file.name + ".sha256"))
        val elapsedMs = (System.nanoTime() - started) / 1e6
        val stem = file.name.removeSuffix(".tflite")
        val linkName = linkName(stem, sha)
        val link = File(links, "$linkName.tflite")
        var note: String? = null
        val path = runCatching {
            if (runCatching { Os.readlink(link.path) }.getOrNull() != file.absolutePath) {
                link.delete()
                Os.symlink(file.absolutePath, link.path)
            }
            link
        }.getOrElse { error ->
            note = "no link (${error.message}); the cache entry is named after the file"
            file
        }
        val root = cacheRoot(context)
        root.listFiles { entry ->
            entry.isDirectory && entry.name.startsWith("$stem-") && entry.name != linkName &&
                isLinkName(entry.name, stem)
        }?.forEach { it.deleteRecursively() }
        links.listFiles { entry ->
            entry.name.startsWith("$stem-") && entry.name != link.name &&
                isLinkName(entry.name.removeSuffix(".tflite"), stem)
        }?.forEach { it.delete() }
        val cacheDir = File(root, path.name.removeSuffix(".tflite"))
        val plain = File(root, stem)
        return Prepared(
            file = file,
            path = path,
            sha256 = sha,
            sha256Ms = elapsedMs,
            cacheDir = cacheDir,
            cachedBefore = holdsGraph(cacheDir) || (plain != cacheDir && holdsGraph(plain)),
            note = note,
            plainCacheDir = plain
        )
    }

    fun linkName(stem: String, sha256: String): String = "$stem-${sha256.take(12)}"

    private fun isLinkName(name: String, stem: String): Boolean =
        name.length == stem.length + 13 &&
            name.substring(stem.length + 1).all { it in '0'..'9' || it in 'a'..'f' }

    /** True when [directory] holds a compiled graph (a `.tflite` at any depth). */
    fun holdsGraph(directory: File): Boolean =
        directory.isDirectory && directory.walkTopDown().any { it.isFile && it.name.endsWith(".tflite") }

    fun bytes(directory: File): Long =
        if (!directory.exists()) 0L else directory.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256Cached(file: File, memo: File): String {
        val key = "${file.length()} ${file.lastModified()}"
        runCatching {
            val parts = memo.readText().trim().split(" ")
            if (parts.size == 3 && "${parts[0]} ${parts[1]}" == key && parts[2].length == 64) return parts[2]
        }
        val sha = sha256(file)
        runCatching { memo.writeText("$key $sha\n") }
        return sha
    }

    /**
     * A run's accelerator claim. [requested] is not evidence: only a LiteRT log line that names the dispatch
     * delegate taking the graph makes [reported] NPU. No evidence means CPU, which is what the UI must say.
     */
    data class RunEvidence(val requested: Accelerator, val delegateLog: String?) {
        val tookNpu: Boolean get() = requested == Accelerator.NPU && !delegateLog.isNullOrBlank()
        val reported: Accelerator get() = if (tookNpu) Accelerator.NPU else Accelerator.CPU
        val note: String
            get() = when {
                tookNpu -> "NPU dispatch took the graph"
                requested == Accelerator.NPU -> "NPU was requested but no delegate log proved it took the graph; " +
                    "the run is reported as CPU"
                else -> "requested ${requested.name.lowercase()}; no NPU claim"
            }
    }

    fun evidence(requested: Accelerator, liteRtDelegateLog: String?): RunEvidence =
        RunEvidence(requested, liteRtDelegateLog?.takeIf { it.isNotBlank() })
}
