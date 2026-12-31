package com.tharunbirla.intruderselfie

import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

// Manual labels remain separate. Reuse these predictions only for the same set of samples.
internal class UnlockTagCache(directory: File, profiles: Profiles) {
    private val file = AtomicFile(File(directory, "unlock-tags.json"))
    val issues = mutableMapOf<String, String>()
    private val version = profileVersion(profiles)
    val exists get() = file.baseFile.exists()
    fun delete() = file.delete()

    fun read(keys: Set<String>): MutableMap<String, String> {
        val result = mutableMapOf<String, String>()
        val json = runCatching { JSONObject(String(file.readFully())) }.getOrNull() ?: return result
        if (json.optLong("version") != version) return result
        val labels = json.optJSONObject("tags") ?: return result
        val quality = json.optJSONObject("quality")
        for (key in keys) {
            if (labels.has(key)) result[key] = labels.getString(key)
            if (quality?.has(key) == true) issues[key] = quality.getString(key)
        }
        return result
    }

    fun save(tags: Map<String, String>) {
        val json = JSONObject().put("version", version).put("tags", JSONObject(tags)).put("quality", JSONObject(issues))
        val stream = file.startWrite()
        try {
            stream.write(json.toString().toByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }
}

internal fun profileVersion(profiles: Profiles): Long = profiles.toSortedMap().entries.fold(4L) { hash, (name, samples) ->
        samples.fold(hash * 31 + name.hashCode()) { acc, sample -> acc * 31 + sample.contentHashCode() }
    }
