package com.kiku.pipeline.retrieval

/** The one tokenisation both BM25 and similarity checks use, so a "word" means the same thing everywhere. */
internal object SearchText {

    private val TOKEN = Regex("[\\p{L}\\p{N}]+")

    /** Lowercased letter/number runs. `SKU-4417` becomes `sku`, `4417` and remains retrievable by either. */
    fun tokens(text: String): List<String> = TOKEN.findAll(text.lowercase()).map { it.value }.toList()

    fun cosine(a: FloatArray, b: FloatArray): Double {
        if (a.size != b.size || a.isEmpty()) return 0.0
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i].toDouble() * b[i]
            na += a[i].toDouble() * a[i]
            nb += b[i].toDouble() * b[i]
        }
        val denominator = kotlin.math.sqrt(na) * kotlin.math.sqrt(nb)
        return if (denominator == 0.0) 0.0 else dot / denominator
    }
}
