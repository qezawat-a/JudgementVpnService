package com.judgementray.app.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.judgementray.app.data.local.BackupManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class BackupViewModel @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val backup: BackupManager,
) : ViewModel() {
    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status

    fun export(uri: android.net.Uri) = viewModelScope.launch {
        runCatching {
            val text = backup.export()
            withContext(Dispatchers.IO) {
                context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } ?: error("Can't write file")
            }
        }.onSuccess { _status.value = "Backup saved" }
            .onFailure { _status.value = "Export failed: ${it.message}" }
    }

    fun import(uri: android.net.Uri, restoreSettings: Boolean) = viewModelScope.launch {
        runCatching {
            val text = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } ?: error("Can't read file")
            }
            backup.import(text, restoreSettings)
        }.onSuccess { (p, g) -> _status.value = "Restored $p server(s) and $g group(s)" }
            .onFailure { _status.value = "Import failed: ${it.message}" }
    }
}

@Composable
fun BackupDialog(viewModel: BackupViewModel, onDismiss: () -> Unit) {
    val status by viewModel.status.collectAsState()
    var restoreSettings by remember { mutableStateOf(true) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) viewModel.export(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.import(uri, restoreSettings)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Backup & restore") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("A backup holds every server (with passwords/keys), group, subscription and setting. Keep it private.",
                    style = MaterialTheme.typography.bodyMedium)
                Button(onClick = { exportLauncher.launch("judgement-ray-backup.json") }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Upload, null); Spacer(Modifier.width(8.dp)); Text("Export to file")
                }
                OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/*", "*/*")) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Download, null); Spacer(Modifier.width(8.dp)); Text("Import from file")
                }
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(checked = restoreSettings, onCheckedChange = { restoreSettings = it })
                    Text("Also restore settings on import")
                }
                status?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
