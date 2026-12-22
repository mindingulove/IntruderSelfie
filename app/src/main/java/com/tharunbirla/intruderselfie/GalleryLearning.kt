package com.tharunbirla.intruderselfie

import android.content.SharedPreferences

// SFace cosine similarity, not a probability. Recognition itself uses 0.40.
internal const val SAMPLE_THRESHOLD = 0.65
internal const val AUTO_LIMIT = 12

internal fun Profiles.sampleScore(vector: FloatArray): Double? {
    val score = get(OWNER)?.maxOfOrNull { similarity(it, vector) } ?: return null
    if (!score.isFinite() || score < SAMPLE_THRESHOLD) return null
    if (any { (name, others) -> name != OWNER && others.any { similarity(it, vector) > score - .15 } }) return null
    return score
}

internal class GalleryLearning(private val confirmed: Profiles, prefs: SharedPreferences) {
    private val excluded = mutableSetOf<Long>()
    private val blocked = prefs.getStringSet("removedAutoSamples", emptySet()).orEmpty()
    private val best = mutableListOf<Pair<Double, Candidate>>()
    val samples get() = best.map { it.second }

    init {
        fun exclude(key: String) {
            key.substringBefore('@').substringAfterLast('/').toLongOrNull()?.let { excluded.add(it) }
        }
        prefs.getStringSet("hiddenPhotos", emptySet()).orEmpty().forEach(::exclude)
        prefs.getStringSet("rejectedMatches", emptySet()).orEmpty()
            .filter { it.endsWith("|${personKey(OWNER)}") }.forEach(::exclude)
        for ((key, value) in prefs.all) {
            if (key.startsWith("label:") && value != OWNER) exclude(key)
        }
    }

    fun consider(id: Long, vector: FloatArray, load: () -> Candidate?) {
        if (id in excluded || vector.contentHashCode().toString() in blocked) return
        val score = confirmed.sampleScore(vector) ?: return
        if (score >= .98 || (best.size == AUTO_LIMIT && score <= best.last().first)) return
        val duplicate = best.firstOrNull { similarity(it.second.vector, vector) >= .95 }
        if (duplicate != null && duplicate.first >= score) return
        val candidate = load() ?: return
        if (candidate.issue != null) return
        if (duplicate != null) best.remove(duplicate)
        best.add(score to candidate.copy(photoIds = setOf(id)))
        best.sortByDescending { it.first }
        if (best.size > AUTO_LIMIT) best.removeAt(AUTO_LIMIT)
    }
}
