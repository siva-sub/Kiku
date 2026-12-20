package com.kiku.app.controller

import com.kiku.ml.embedding.EmbeddingException
import com.kiku.ml.embedding.EmbeddingFailure
import kotlin.math.sqrt

/** One citation and cache entry, even when the encoder needs several physical microbatches. */
internal suspend fun boundedEmbedding(text: String, encode: suspend (String) -> FloatArray): FloatArray {
    val queue = ArrayDeque<String>()
    queue.add(text)
    var sum: DoubleArray? = null
    var splits = 0
    while (queue.isNotEmpty()) {
        val part = queue.removeFirst()
        val vector = try {
            encode(part)
        } catch (failure: EmbeddingException) {
            if (failure.failure != EmbeddingFailure.INPUT_TOO_LONG || ++splits > 31 || part.length < 4) throw failure
            val cut = splitPoint(part)
            queue.addFirst(part.substring(cut))
            queue.addFirst(part.substring(0, cut))
            continue
        }
        if (splits == 0) return vector
        val combined = sum ?: DoubleArray(vector.size).also { sum = it }
        require(combined.size == vector.size)
        vector.indices.forEach { combined[it] += vector[it].toDouble() * part.length }
    }
    val combined = checkNotNull(sum)
    val norm = sqrt(combined.sumOf { it * it })
    require(norm.isFinite() && norm > 0.0)
    return FloatArray(combined.size) { (combined[it] / norm).toFloat() }
}

private fun splitPoint(part: String): Int {
    val middle = part.length / 2
    val space = part.lastIndexOf(' ', middle - 1) + 1
    return when {
        space > middle / 2 -> space
        part[middle].isLowSurrogate() -> middle - 1
        else -> middle
    }
}
