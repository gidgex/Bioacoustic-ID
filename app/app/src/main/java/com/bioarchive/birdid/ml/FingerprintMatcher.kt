package com.bioarchive.birdid.ml

import com.bioarchive.birdid.data.Fingerprint
import kotlin.math.sqrt

/**
 * Compares a 1024-d BirdNET embedding against the bundled per-species
 * fingerprints using cosine similarity.
 *
 * Reference fingerprints are L2-normalised at build time (see
 * analysis/build_database.py) so the cosine reduces to a dot product after
 * we L2-normalise the live embedding here.
 */
class FingerprintMatcher(private val references: List<Fingerprint>) {

    fun match(embedding: FloatArray, topK: Int = 3): List<Match> {
        val normed = l2Normalise(embedding)
        val scored = ArrayList<Match>(references.size)
        for (ref in references) {
            scored.add(Match(ref.commonName, ref.scientificName, dot(normed, ref.vector)))
        }
        scored.sortByDescending { it.similarity }
        return scored.take(topK)
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        val n = minOf(a.size, b.size)
        for (i in 0 until n) s += a[i] * b[i]
        return s
    }

    private fun l2Normalise(v: FloatArray): FloatArray {
        var sumSq = 0.0
        for (x in v) sumSq += (x * x).toDouble()
        val norm = sqrt(sumSq).toFloat()
        if (norm == 0f) return v.copyOf()
        val out = FloatArray(v.size)
        for (i in v.indices) out[i] = v[i] / norm
        return out
    }

    data class Match(val commonName: String, val scientificName: String, val similarity: Float)
}
