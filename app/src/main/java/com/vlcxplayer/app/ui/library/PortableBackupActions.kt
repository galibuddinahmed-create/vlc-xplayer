package com.vlcxplayer.app.ui.library

import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vlcxplayer.app.XPlayerApplication
import com.vlcxplayer.app.data.local.PortableBackup
import com.vlcxplayer.app.data.local.PortableBackupRepository
import com.vlcxplayer.app.data.local.PortableImportPending
import com.vlcxplayer.app.ui.theme.XTextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Survives configuration changes when hosted in [LibraryViewModel]. */
internal class PortableBackupHolder(
    private val app: XPlayerApplication,
    private val scope: CoroutineScope
) {
    private val repo = PortableBackupRepository(app, app.database.playbackStateDao(), app.preferences)

    val status = MutableStateFlow<String?>(null)
    val exportPrompt = MutableStateFlow(false)
    val exportPrivate = MutableStateFlow(false)
    val preview = MutableStateFlow<PortableBackup?>(null)
    val importPrivate = MutableStateFlow(false)
    val applyingImport = MutableStateFlow(false)
    val busy = MutableStateFlow(false)
    private var onRestoredCallback: (() -> Unit)? = null

    fun setStatus(message: String?) {
        status.value = message
    }

    fun openExportPrompt() {
        exportPrivate.value = false
        exportPrompt.value = true
    }

    fun dismissExportPrompt() {
        exportPrompt.value = false
        exportPrivate.value = false
    }

    fun setExportPrivate(value: Boolean) {
        exportPrivate.value = value
    }

    fun consumeExportPrivate(): Boolean {
        val includePrivate = exportPrivate.value
        exportPrivate.value = false
        return includePrivate
    }

    fun exportTo(uri: Uri, includePrivate: Boolean) {
        if (busy.value) return
        busy.value = true
        scope.launch {
            try {
                val (videos, streams) = withContext(NonCancellable) {
                    repo.exportTo(uri, includePrivate)
                }
                status.value = "Backup saved with $videos local playback entries and $streams saved streams."
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                status.value = "Could not save the backup. Check the selected destination and try again."
            } finally {
                busy.value = false
            }
        }
    }

    fun loadPreview(uri: Uri) {
        if (busy.value) return
        busy.value = true
        importPrivate.value = false
        scope.launch {
            try {
                preview.value = repo.preview(uri)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                status.value = "This file is not a valid Velo settings backup. Nothing changed."
            } finally {
                busy.value = false
            }
        }
    }

    fun setImportPrivate(value: Boolean) {
        importPrivate.value = value
    }

    fun dismissPreview() {
        if (!applyingImport.value) preview.value = null
    }

    fun registerRestoredCallback(callback: () -> Unit) {
        onRestoredCallback = callback
    }

    fun applyConfirmed(onRestored: () -> Unit) {
        val backup = preview.value ?: return
        if (applyingImport.value) return
        onRestoredCallback = onRestored
        val includePrivate = importPrivate.value
        applyingImport.value = true
        busy.value = true
        scope.launch {
            try {
                val result = withContext(NonCancellable) {
                    repo.applyConfirmed(backup, includePrivate)
                }
                val folder = if (result.needsFolderGrant) " Link the subtitle folder again in Settings." else ""
                Toast.makeText(
                    app,
                    "Settings restored. Added ${result.addedVideos}/${result.totalVideos} local entries and ${result.addedStreams} saved streams.$folder",
                    Toast.LENGTH_LONG
                ).show()
                preview.value = null
                onRestoredCallback?.invoke()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: PortableImportPending) {
                status.value = "The settings were saved. Velo will retry the history import when the app restarts."
                preview.value = null
            } catch (_: Exception) {
                status.value = "Could not start this import. Check storage and try again."
                preview.value = null
            } finally {
                applyingImport.value = false
                busy.value = false
            }
        }
    }
}

@Composable
internal fun PortableBackupActions(
    enabled: Boolean,
    onBusy: (Boolean) -> Unit,
    onRestored: () -> Unit,
    holder: PortableBackupHolder? = null
) {
    val app = LocalContext.current.applicationContext as? XPlayerApplication ?: return
    val fallbackScope = rememberCoroutineScope()
    val activeHolder = holder ?: remember(app, fallbackScope) { PortableBackupHolder(app, fallbackScope) }
    val latestOnBusy by rememberUpdatedState(onBusy)
    val latestOnRestored by rememberUpdatedState(onRestored)

    val status by activeHolder.status.collectAsState()
    val exportPrompt by activeHolder.exportPrompt.collectAsState()
    val exportPrivate by activeHolder.exportPrivate.collectAsState()
    val preview by activeHolder.preview.collectAsState()
    val importPrivate by activeHolder.importPrivate.collectAsState()
    val applyingImport by activeHolder.applyingImport.collectAsState()
    val busy by activeHolder.busy.collectAsState()

    LaunchedEffect(busy) {
        latestOnBusy(busy)
    }
    LaunchedEffect(latestOnRestored) {
        activeHolder.registerRestoredCallback { latestOnRestored() }
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val includePrivate = activeHolder.consumeExportPrivate()
        if (uri == null) return@rememberLauncherForActivityResult
        activeHolder.exportTo(uri, includePrivate)
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        activeHolder.loadPreview(uri)
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Settings and playback backup", fontSize = 13.sp)
        Text("The JSON includes filenames and watch positions. It never includes private media or its credentials.",
            color = XTextSecondary, fontSize = 11.sp)
        OutlinedButton(
            enabled = enabled,
            onClick = { activeHolder.openExportPrompt() },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Export saved settings and playback") }
        OutlinedButton(
            enabled = enabled,
            onClick = {
                try {
                    restore.launch(arrayOf("application/json", "text/plain"))
                } catch (_: ActivityNotFoundException) {
                    activeHolder.setStatus("No file picker app available on this device.")
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Import saved settings and playback") }
        status?.let { Text(it, color = XTextSecondary, fontSize = 12.sp) }
    }

    if (exportPrompt) AlertDialog(
        onDismissRequest = { activeHolder.dismissExportPrompt() },
        title = { Text("Export settings backup?") },
        text = {
            Column {
                Text("This file is not encrypted. Choose a destination you control.")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = exportPrivate, onCheckedChange = { activeHolder.setExportPrivate(it) })
                    Text("Include API keys, saved stream URLs and subtitle folder reference")
                }
                if (exportPrivate) Text("A stream URL can contain a password or access token. Anyone with the file can read those details.")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                activeHolder.exportPrompt.value = false
                try {
                    export.launch("velo-settings-backup.json")
                } catch (_: ActivityNotFoundException) {
                    activeHolder.setExportPrivate(false)
                    activeHolder.setStatus("No file picker app available on this device.")
                }
            }) { Text("Choose destination") }
        },
        dismissButton = {
            TextButton(onClick = { activeHolder.dismissExportPrompt() }) { Text("Cancel") }
        }
    )

    preview?.let { backup ->
        AlertDialog(
            onDismissRequest = { activeHolder.dismissPreview() },
            title = { Text("Review settings import") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Replace ordinary Velo settings and add up to ${backup.history.size} matching local playback entries. Existing playback history will not be overwritten.")
                    backup.extras?.let { extras ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = importPrivate,
                                onCheckedChange = { activeHolder.setImportPrivate(it) },
                                enabled = !applyingImport
                            )
                            Text("Restore included API keys, ${extras.streams.size} saved streams and subtitle folder reference")
                        }
                        if (extras.subtitleFolderUri != null) Text("Android folder access cannot transfer. Choose the subtitle folder again if it is not already linked on this phone.")
                        if (extras.includesSecrets) Text("Only restore these details from a backup you trust.")
                    }
                    if (applyingImport) Text("Applying…")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !applyingImport && enabled,
                    onClick = { activeHolder.applyConfirmed { latestOnRestored() } }
                ) { Text("Apply import") }
            },
            dismissButton = {
                TextButton(enabled = !applyingImport, onClick = { activeHolder.dismissPreview() }) { Text("Cancel") }
            }
        )
    }
}
