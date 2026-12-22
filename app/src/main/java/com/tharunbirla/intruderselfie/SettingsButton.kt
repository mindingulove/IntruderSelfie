package com.tharunbirla.intruderselfie

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsButton(title: String, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { open = true }) { Icon(Icons.Default.Settings, "$title settings") }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("$title settings") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Done") } }
    )
}

@Composable
internal fun QualitySetting(index: FaceGalleryIndex, count: Int? = null) {
    val show by index.showFiltered.collectAsState()
    val issues by index.filtered.collectAsState()
    PreferenceRow("Filter low-quality images", !show) { index.toggleFiltered() }
    Text("Hides images without a detected face, likely memes, animals, drawings and unclear faces on both tabs. Filtering resumes on restart. ${count ?: issues.size} photos flagged.",
        style = MaterialTheme.typography.bodySmall)
}
