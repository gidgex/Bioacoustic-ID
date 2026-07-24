package com.bioarchive.birdid.data

data class Species(
    val commonName: String,
    val scientificName: String,
    val family: String,
    val lengthCm: Int?,
    val habitat: String,
    val voice: String,
    val behavior: String,
    val range: String,
    val iucnStatus: String,
    val fact: String,
)

data class Fingerprint(
    val commonName: String,
    val scientificName: String,
    val sampleWindows: Int,
    val vector: FloatArray, // L2-normalised, length = 1024
)

data class Detection(
    val timestampMs: Long,
    val commonName: String,
    val scientificName: String,
    val birdnetConfidence: Float,
    val referenceSimilarity: Float, // cosine similarity to nearest catalogue recording
)

/**
 * Lightweight, Wikipedia-sourced summary for any of the 6,522 BirdNET species.
 * Bundled at build time by analysis/fetch_species_details.py, so it's offline
 * at runtime. Keyed by scientific name (unique across the dataset).
 */
data class SpeciesSummary(
    val scientificName: String,
    val commonName: String,
    val family: String,
    val description: String, // first paragraph of the Wikipedia article
    val wikipediaTitle: String,
)
