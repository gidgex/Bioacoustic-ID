package com.bioarchive.birdid.data

import android.content.Context
import org.json.JSONObject

/** Loads the bundled species metadata + fingerprint database from /assets. */
class SpeciesRepository private constructor(
    val species: Map<String, Species>,
    val fingerprints: List<Fingerprint>,
    val summaries: Map<String, SpeciesSummary>, // keyed by scientific name
) {
    fun get(common: String): Species? = species[common]
    fun getSummary(scientificName: String): SpeciesSummary? = summaries[scientificName]

    companion object {
        fun load(context: Context): SpeciesRepository {
            val species = loadMetadata(context)
            val fingerprints = loadFingerprints(context)
            val summaries = loadSummaries(context)
            return SpeciesRepository(species, fingerprints, summaries)
        }

        private fun loadSummaries(context: Context): Map<String, SpeciesSummary> {
            // Optional: only present if analysis/fetch_species_details.py has
            // been run. Absence is normal and not an error.
            val text = try {
                context.assets.open("species_summaries.json")
                    .bufferedReader().use { it.readText() }
            } catch (_: Throwable) {
                return emptyMap()
            }
            val root = try {
                JSONObject(text).getJSONObject("species")
            } catch (_: Throwable) {
                return emptyMap()
            }
            val out = HashMap<String, SpeciesSummary>(root.length())
            val keys = root.keys()
            while (keys.hasNext()) {
                val sciName = keys.next()
                val o = root.getJSONObject(sciName)
                out[sciName] = SpeciesSummary(
                    scientificName = sciName,
                    commonName = o.optString("common_name"),
                    family = o.optString("family"),
                    description = o.optString("description"),
                    wikipediaTitle = o.optString("wikipedia_title"),
                )
            }
            return out
        }

        private fun loadMetadata(context: Context): Map<String, Species> {
            val text = context.assets.open("species_metadata.json")
                .bufferedReader().use { it.readText() }
            val root = JSONObject(text).getJSONObject("species")
            val out = mutableMapOf<String, Species>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                val o = root.getJSONObject(name)
                out[name] = Species(
                    commonName = name,
                    scientificName = o.optString("scientific_name"),
                    family = o.optString("family"),
                    lengthCm = if (o.has("length_cm")) o.optInt("length_cm") else null,
                    habitat = o.optString("habitat"),
                    voice = o.optString("voice"),
                    behavior = o.optString("behavior"),
                    range = o.optString("range"),
                    iucnStatus = o.optString("iucn_status"),
                    fact = o.optString("fact"),
                )
            }
            return out
        }

        private fun loadFingerprints(context: Context): List<Fingerprint> {
            val text = context.assets.open("species_fingerprints.json")
                .bufferedReader().use { it.readText() }
            val root = JSONObject(text)
            val arr = root.getJSONArray("species")
            val out = ArrayList<Fingerprint>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val vec = o.getJSONArray("fingerprint")
                val v = FloatArray(vec.length())
                for (j in 0 until vec.length()) v[j] = vec.getDouble(j).toFloat()
                out.add(
                    Fingerprint(
                        commonName = o.getString("common_name"),
                        scientificName = o.optString("scientific_name"),
                        sampleWindows = o.optInt("sample_windows"),
                        vector = v,
                    )
                )
            }
            return out
        }
    }
}
