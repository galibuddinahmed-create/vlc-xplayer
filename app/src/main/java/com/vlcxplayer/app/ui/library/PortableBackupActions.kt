package com.vlcxplayer.app.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vlcxplayer.app.XPlayerApplication
import com.vlcxplayer.app.data.local.PortableBackupRepository
import com.vlcxplayer.app.ui.theme.XTextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Included as a separate UI unit so portable data cannot accidentally use Settings' secret-bearing form. */
@Composable
internal fun PortableBackupActions(enabled: Boolean, onBusy: (Boolean) -> Unit, onRestored: () -> Unit) {
    val app = LocalContext.current.applicationContext as? XPlayerApplication ?: return
    val repo = remember(app) { PortableBackupRepository(app, app.database.playbackStateDao(), app.preferences) }
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        onBusy(true)
        scope.launch {
            try {
                val count = repo.exportTo(uri)
                status = "Backup saved with $count local playback entries."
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
        scope.launch {
            try {
                val (added, total) = repo.importFrom(uri)
                android.widget.Toast.makeText(app, "Settings restored. $added of $total local playback entries added.",
                    android.widget.Toast.LENGTH_LONG).show()
                onRestored()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                status = "Could not finish restoring. Choose a valid Velo backup and check media access."
            } finally {
                onBusy(false)
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Settings and playback backup", fontSize = 13.sp)
        Text(
            "The JSON lists filenames and watch positions. It excludes Vault data, API keys and streams. " +
                "Import replaces ordinary settings and adds matching local entries without overwriting existing history.",
            color = XTextSecondary, fontSize = 11.sp
        )
        OutlinedButton(enabled = enabled, onClick = { export.launch("velo-settings-backup.json") },
            modifier = Modifier.fillMaxWidth()) { Text("Export saved settings and playback") }
        OutlinedButton(enabled = enabled, onClick = { restore.launch(arrayOf("application/json", "text/plain")) },
            modifier = Modifier.fillMaxWidth()) { Text("Import saved settings and playback") }
        status?.let { Text(it, color = XTextSecondary, fontSize = 12.sp) }
    }
}
