package com.vlcxplayer.app.ui.library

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import kotlinx.coroutines.launch

@Composable
internal fun PortableBackupActions(enabled: Boolean, onBusy: (Boolean) -> Unit, onRestored: () -> Unit) {
    val app = LocalContext.current.applicationContext as? XPlayerApplication ?: return
    val repo = remember(app) { PortableBackupRepository(app, app.database.playbackStateDao(), app.preferences) }
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var exportPrompt by remember { mutableStateOf(false) }
    var exportPrivate by rememberSaveable { mutableStateOf(false) }
    var preview by remember { mutableStateOf<PortableBackup?>(null) }
    var importPrivate by remember { mutableStateOf(false) }
    var applyingImport by remember { mutableStateOf(false) }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val includePrivate = exportPrivate
        exportPrivate = false
        if (uri == null) return@rememberLauncherForActivityResult
        onBusy(true)
        scope.launch {
            try {
                val (videos, streams) = repo.exportTo(uri, includePrivate)
                status = "Backup saved with $videos local playback entries and $streams saved streams."
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                status = "Could not save the backup. Check the selected destination and try again."
            } finally {
                onBusy(false)
            }
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        onBusy(true)
        importPrivate = false
        scope.launch {
            try {
                preview = repo.preview(uri)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                status = "This file is not a valid Velo settings backup. Nothing changed."
            } finally {
                onBusy(false)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Settings and playback backup", fontSize = 13.sp)
        Text("The JSON includes filenames and watch positions. It never includes private media or its credentials.",
            color = XTextSecondary, fontSize = 11.sp)
        OutlinedButton(enabled = enabled, onClick = { exportPrivate = false; exportPrompt = true },
            modifier = Modifier.fillMaxWidth()) { Text("Export saved settings and playback") }
        OutlinedButton(enabled = enabled, onClick = { restore.launch(arrayOf("application/json", "text/plain")) },
            modifier = Modifier.fillMaxWidth()) { Text("Import saved settings and playback") }
        status?.let { Text(it, color = XTextSecondary, fontSize = 12.sp) }
    }

    if (exportPrompt) AlertDialog(
        onDismissRequest = { exportPrompt = false; exportPrivate = false },
        title = { Text("Export settings backup?") },
        text = {
            Column {
                Text("This file is not encrypted. Choose a destination you control.")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = exportPrivate, onCheckedChange = { exportPrivate = it })
                    Text("Include API keys, saved stream URLs and subtitle folder reference")
                }
                if (exportPrivate) Text("A stream URL can contain a password or access token. Anyone with the file can read those details.")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                exportPrompt = false
                export.launch("velo-settings-backup.json")
            }) { Text("Choose destination") }
        },
        dismissButton = { TextButton(onClick = { exportPrompt = false; exportPrivate = false }) { Text("Cancel") } }
    )

    preview?.let { backup ->
        AlertDialog(
            onDismissRequest = { if (!applyingImport) preview = null },
            title = { Text("Review settings import") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Replace ordinary Velo settings and add up to ${backup.history.size} matching local playback entries. Existing playback history will not be overwritten.")
                    backup.extras?.let { extras ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = importPrivate, onCheckedChange = { importPrivate = it }, enabled = !applyingImport)
                            Text("Restore included API keys, ${extras.streams.size} saved streams and subtitle folder reference")
                        }
                        if (extras.subtitleFolderUri != null) Text("Android folder access cannot transfer. Choose the subtitle folder again if it is not already linked on this phone.")
                        if (extras.includesSecrets) Text("Only restore these details from a backup you trust.")
                    }
                    if (applyingImport) Text("Applying…")
                }
            },
            confirmButton = {
                TextButton(enabled = !applyingImport && enabled, onClick = {
                    applyingImport = true
                    onBusy(true)
                    scope.launch {
                        try {
                            val result = repo.applyConfirmed(backup, importPrivate)
                            val folder = if (result.needsFolderGrant) " Link the subtitle folder again in Settings." else ""
                            android.widget.Toast.makeText(app,
                                "Settings restored. Added ${result.addedVideos}/${result.totalVideos} local entries and ${result.addedStreams} saved streams.$folder",
                                android.widget.Toast.LENGTH_LONG).show()
                            preview = null
                            onRestored()
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: PortableImportPending) {
                            status = "The settings were saved. Velo will retry the history import when the app restarts."
                            preview = null
                        } catch (_: Exception) {
                            status = "Could not start this import. Check storage and try again."
                            preview = null
                        } finally {
                            applyingImport = false
                            onBusy(false)
                        }
                    }
                }) { Text("Apply import") }
            },
            dismissButton = {
                TextButton(enabled = !applyingImport, onClick = { preview = null }) { Text("Cancel") }
            }
        )
    }
}
