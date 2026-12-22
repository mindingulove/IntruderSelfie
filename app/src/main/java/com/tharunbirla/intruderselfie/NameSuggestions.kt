package com.tharunbirla.intruderselfie

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.Normalizer

private val marks = Regex("\\p{M}+")
// Keep original spellings for display. Only the matching key loses accents and spaces.
internal fun nameKey(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFKD)
    .uppercase().lowercase().replace(marks, "").filterNot { it.isWhitespace() || it == '\u200B' }

// Only explicit owner enrollment may suppress non-owner alerts.
internal fun personKey(name: String): String = if (name == OWNER) "owner:" else "name:" + nameKey(name)

internal fun hiddenKey(key: String): String =
    if (key.startsWith("name:")) personKey(key.removePrefix("name:")) else key

private fun distance(a: String, b: String): Int {
    var row = IntArray(b.length + 1) { it }
    for (i in a.indices) {
        val next = IntArray(b.length + 1)
        next[0] = i + 1
        for (j in b.indices) next[j + 1] = minOf(next[j] + 1, row[j + 1] + 1,
            row[j] + if (a[i] == b[j]) 0 else 1)
        row = next
    }
    return row.last()
}

internal fun suggestedNames(input: String, saved: List<String>, matches: List<String>): List<String> {
    val query = nameKey(input)
    val votes = matches.groupingBy(::nameKey).eachCount()
    return (saved + matches).distinctBy(::nameKey).filter {
        it.isNotBlank() && it != NOT_RECOGNIZED && it != "Unknown" && it != input
    }.mapNotNull { name ->
        val key = nameKey(name)
        val rank = when {
            query.isEmpty() || key.startsWith(query) -> 0
            query in key -> 1
            query.length >= 3 && distance(query, key) <= if (query.length > 5) 2 else 1 -> 2
            else -> return@mapNotNull null
        }
        Triple(name, rank, votes[key] ?: 0)
    }.sortedWith(compareBy<Triple<String, Int, Int>> { it.second }.thenByDescending { it.third })
        .take(6).map { it.first }.sortedBy { it == OWNER }
}

@Composable
internal fun NameSuggestions(input: String, names: List<String>, matches: List<String> = emptyList(),
                             choose: (String) -> Unit) {
    val choices = suggestedNames(input, names, matches)
    if (choices.isEmpty()) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        choices.forEach { name ->
            SuggestionChip(onClick = { choose(name) }, label = { Text(name) })
        }
    }
}
