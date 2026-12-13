package com.vlcxplayer.app.ui.library

import com.vlcxplayer.app.ui.theme.AccentText
import android.net.Uri
import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vlcxplayer.app.MainActivity
import com.vlcxplayer.app.data.local.VaultVideoEntity
import com.vlcxplayer.app.data.vault.VaultArchive
import com.vlcxplayer.app.data.vault.VaultFolderProbe
import com.vlcxplayer.app.ui.theme.*

private enum class RecoveryPage { HOME, TEACH_SETUP, SETUP, RECOVER, TRASH, ERASE, DISCONNECT }

@Composable
private fun RecoveryModelExplanation() {
    Text("Your PIN opens Vault on this phone.", color = XTextPrimary)
    Text("Your recovery code is the password for your backup. Save it in your email or password manager. On a new phone, signing into the storage account gives you the files; entering their recovery code proves they’re yours.", color = XTextSecondary)
    Text("If you lose the code, the backup cannot be opened. Velo has no account or server that can reset it.", color = XTextSecondary)
}

@Composable
internal fun VaultRecoveryPanel(items: List<VaultVideoEntity>, vm: LibraryViewModel = viewModel()) {
    val context = LocalContext.current
    val manager = vm.backups
    val enabled by manager.enabled.collectAsState()
    val health by manager.health.collectAsState()
    val orphans by vm.vaultOrphanInventory.collectAsState()
    LaunchedEffect(Unit) { vm.auditVaultOnOpen() }
    val setupCandidate by vm.pendingVaultBackupSetup.collectAsState()
    LaunchedEffect(enabled) { vm.checkBackupFolderHealth() }
    val ids by manager.checkedIds.collectAsState()
    val progress by manager.progress.collectAsState()
    val message by manager.message.collectAsState()
    val alreadyInTrash by manager.alreadyInTrashIds.collectAsState()
    val restoreNeedsBackup by manager.restoreNeedsBackup.collectAsState()
    val trash by vm.trash.collectAsState(initial = emptyList())
    val all = items + trash
    val verified = all.count { it.id in ids }
    val accent = if (enabled && verified == all.size) SecondaryAccent else AccentText
    val status = when {
        !enabled -> "Backup off • originals kept"
        health.available == false -> "Backup folder unavailable • originals kept"
        health.missingVerifiedCopies > 0 -> "Backup files missing • check folder"
        all.isEmpty() -> "Automatic backup on"
        else -> "$verified of ${all.size} verified at last check"
    }
    var page by remember {
        mutableStateOf<RecoveryPage?>(if (setupCandidate == null) null else RecoveryPage.SETUP)
    }
    var pending by remember { mutableStateOf<VaultVideoEntity?>(null) }
    var folder by remember { mutableStateOf<Uri?>(null) }
    var input by remember { mutableStateOf("") }
    val code = setupCandidate?.code.orEmpty()
    var revealCode by remember { mutableStateOf(false) }
    var recoveryProbe by remember { mutableStateOf<VaultFolderProbe?>(null) }
    LaunchedEffect(folder) {
        recoveryProbe = null
        folder?.let { recoveryProbe = manager.probeFolder(it) }
    }
    LaunchedEffect(setupCandidate) {
        if (setupCandidate == null && page == RecoveryPage.SETUP) page = null
    }
    // Keep the non-secret operation kind across recreation, never the recovery code or PIN.
    var pickerMode by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val operation = pickerMode
        pickerMode = null
        if (uri != null && operation != null) {
            if (operation == "setup" && manager.configuredFolderMatches(uri)) {
                page = null
                vm.clearPendingBackupSetup()
                vm.manageBackups(uri, null, false)
            } else {
                input = ""
                revealCode = false
                if (operation == "recover") {
                    folder = uri
                    vm.clearPendingBackupSetup()
                    page = RecoveryPage.RECOVER
                } else {
                    folder = null
                    vm.prepareBackupSetup(uri)
                    page = RecoveryPage.SETUP
                }
            }
        }
    }
    fun pick(restore: Boolean) {
        pickerMode = if (restore) "recover" else "setup"
        generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<MainActivity>().firstOrNull()?.pickingVaultFolder()
        picker.launch(null)
    }
    fun close() {
        page = null
        vm.clearPendingBackupSetup()
        input = ""
        revealCode = false
        folder = null
        pending = null
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
        .background(accent.copy(alpha = 0.09f), RoundedCornerShape(8.dp)),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable { page = RecoveryPage.HOME }.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.Backup, null, tint = accent)
            Column(Modifier.weight(1f)) {
                Text("Backup & recovery", fontWeight = FontWeight.SemiBold, color = XTextPrimary, fontSize = 14.sp)
                Text(status, color = accent, fontSize = 12.sp)
            }
            Icon(Icons.Default.ChevronRight, null, tint = accent)
        }
        TextButton(onClick = { page = RecoveryPage.TRASH }) {
            Icon(Icons.Default.DeleteOutline, "Vault trash", tint = XTextSecondary)
            Text(" ${trash.size}", color = XTextSecondary)
        }
    }
    val secure = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)
    val surface = LocalXColors.current.surface
    if (progress != null || message != null) {
        AlertDialog(onDismissRequest = {
            if (progress == null) {
                manager.message.value = null
                manager.dismissRestoreReminder()
            }
        },
            properties = secure, containerColor = surface,
            title = { Text("Vault backup", color = XTextPrimary) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (progress != null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = SecondaryAccent)
                Text(progress ?: message.orEmpty(), color = XTextSecondary)
                if (progress == null && restoreNeedsBackup) {
                    Text("Recovered files are not protected by automatic backup until you back them up again.", color = XTextPrimary)
                }
                if (progress == null && trash.any { it.id in alreadyInTrash }) {
                    Text("Matching items in Vault trash stay there until you restore them.", color = XTextSecondary)
                }
            } },
            confirmButton = {
                if (progress == null && restoreNeedsBackup) {
                    TextButton(onClick = {
                        manager.message.value = null
                        manager.dismissRestoreReminder()
                        page = if (enabled) RecoveryPage.HOME else RecoveryPage.TEACH_SETUP
                    }) { Text(if (enabled) "Verify backup" else "Set up backup") }
                } else if (progress == null && trash.any { it.id in alreadyInTrash }) {
                    TextButton(onClick = {
                        manager.message.value = null
                        page = RecoveryPage.TRASH
                    }) { Text("Open Vault trash") }
                } else if (progress == null) {
                    TextButton(onClick = { manager.message.value = null }) { Text("Done") }
                }
            },
            dismissButton = {
                if (progress == null && (restoreNeedsBackup || trash.any { it.id in alreadyInTrash })) {
                    TextButton(onClick = { manager.message.value = null; manager.dismissRestoreReminder() }) { Text("Done") }
                }
            })
        return
    }
    val current = page ?: return
    val validCode = current in setOf(RecoveryPage.SETUP, RecoveryPage.RECOVER) &&
        remember(input) { runCatching { VaultArchive.parseCode(input).fill(0) }.isSuccess }
    val selectedTree = if (current == RecoveryPage.SETUP) setupCandidate?.folder else folder
    val folderProbe = if (current == RecoveryPage.SETUP) setupCandidate?.probe else recoveryProbe
    val existingCode = current == RecoveryPage.RECOVER || folderProbe?.containsBackups == true
    val ready = validCode && selectedTree != null && folderProbe?.readable == true &&
        (if (current == RecoveryPage.RECOVER) folderProbe.containsBackups
        else existingCode || (code.isNotEmpty() && input.filter { it.isLetterOrDigit() }.equals(code.replace("-", ""), true)))
    AlertDialog(onDismissRequest = ::close, properties = secure, containerColor = surface,
        title = { Text(when (current) {
            RecoveryPage.HOME -> "Backup & recovery"
            RecoveryPage.TEACH_SETUP -> "Protect your Vault off this phone"
            RecoveryPage.SETUP -> "Connect backup folder"
            RecoveryPage.RECOVER -> "Recover your vault"
            RecoveryPage.TRASH -> "Vault trash"
            RecoveryPage.ERASE -> "Erase local copy?"
            RecoveryPage.DISCONNECT -> "Turn off automatic backup?"
        }, color = XTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold) },
        text = {
            if (current == RecoveryPage.TRASH) {
                LazyColumn(Modifier.heightIn(max = 370.dp)) {
                    if (trash.isEmpty()) item { Text("Trash is empty", color = XTextSecondary) }
                    items(trash, key = { it.id }) { item ->
                        Text(item.displayName, color = XTextPrimary, maxLines = 2)
                        if (item.id in alreadyInTrash) Text("Matches a recovered backup", color = SecondaryAccent, fontSize = 11.sp)
                        Row {
                            TextButton(onClick = { vm.undoRemoval(item) }) { Text("Restore to vault", color = SecondaryAccent) }
                            TextButton(onClick = { pending = item; page = RecoveryPage.ERASE }) { Text("Erase", color = XRedDanger) }
                        }
                    }
                }
            } else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (current) {
                    RecoveryPage.HOME -> {
                        Text(status, color = accent, fontWeight = FontWeight.Bold)
                        orphans?.takeIf { it.count > 0 }?.let {
                            val bytes = com.vlcxplayer.app.data.media.Formatters.formatFileSize(it.encryptedBytes)
                            Text("${it.count} encrypted files ($bytes) are not in the current Vault index. Velo kept them.", color = AccentText)
                        }
                        Text("Choose a dedicated folder. Velo backs up existing files, trash and future imports. Deleting a local item never deletes a backup.", color = XTextSecondary)
                        Text("For phone loss, keep the folder on a separate drive or sync it off-device. Check that sync finishes. Store the code separately.", color = XTextPrimary)
                        if (enabled) {
                            Text("Folder: ${health.folderName ?: "Selected backup folder"}", color = XTextPrimary)
                            val last = health.lastVerifiedAtMs
                            Text(if (last > 0) "Last verification: " + java.text.DateFormat.getDateTimeInstance(
                                java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT
                            ).format(java.util.Date(last)) else "No verification date recorded yet.", color = XTextSecondary)
                            Text("$verified of ${all.size} Vault items verified, including Trash.", color = XTextSecondary)
                            if (health.missingVerifiedCopies > 0) {
                                Text("${health.missingVerifiedCopies} previously verified backup files are missing from this folder. Check sync or run Back up & verify.", color = XRedDanger)
                            }
                            if (health.available == false) {
                                Text("Velo can’t access the selected folder. Reconnect its drive or choose the same folder again. Keep your originals.", color = XRedDanger)
                            }
                            Button(onClick = { close(); vm.manageBackups(null, null, false) }, modifier = Modifier.fillMaxWidth()) { Text("Back up & verify") }
                            TextButton(onClick = { page = RecoveryPage.DISCONNECT }) { Text("Turn off automatic backup") }
                            Text("Your current folder stays active until the new folder verifies. Old backups still need their original code.", color = XTextSecondary)
                        }
                        OutlinedButton(onClick = { page = RecoveryPage.TEACH_SETUP }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (enabled) "Change backup folder" else "Set up automatic backup")
                        }
                        OutlinedButton(onClick = { pick(true) }, modifier = Modifier.fillMaxWidth()) { Text("Restore from backup") }
                    }
                    RecoveryPage.TEACH_SETUP -> {
                        RecoveryModelExplanation()
                        Text("Choose a folder that syncs off-phone, such as a folder in Drive, or a separate drive you can securely keep. A phone-only folder is lost if this phone is lost.", color = XTextPrimary)
                    }
                    RecoveryPage.SETUP, RecoveryPage.RECOVER -> {
                        if (current == RecoveryPage.SETUP) RecoveryModelExplanation()
                        else Text("Restore adds files to this Vault. It keeps your current files and PIN and skips duplicate files.", color = XTextPrimary)
                        if (folderProbe?.appearsLocal == true) {
                            Text("This looks like device storage. Choose a synced folder or a separate drive if you want protection from losing this phone.", color = AccentText)
                        }
                        when {
                            folderProbe == null -> Text("Checking the folder contents…", color = XTextSecondary)
                            !folderProbe.readable -> {
                                Text("Velo could not read this folder. Reconnect its provider or choose the folder again. No code was created.", color = XRedDanger)
                                TextButton(onClick = { pick(current == RecoveryPage.RECOVER) }) { Text("Choose folder") }
                            }
                            current == RecoveryPage.RECOVER && !folderProbe.containsBackups -> {
                                Text("No .velo backups found. Choose the folder containing the backup files.", color = XTextSecondary)
                                TextButton(onClick = { pick(true) }) { Text("Choose folder") }
                            }
                            existingCode -> {
                                Text("Velo found backup files. Enter this folder’s original recovery code. The PIN will not open them.", color = XTextPrimary)
                            }
                            code.isEmpty() -> {
                                Text("This folder does not have an existing backup code. Generate a new one for this folder.", color = XTextPrimary)
                                OutlinedButton(onClick = vm::generateBackupSetupCode) { Text("Generate a new code") }
                            }
                            else -> {
                                Text("New code generated for this folder. If Vault auto-locks, unlocking resumes setup with this same code.", color = XTextPrimary)
                                if (revealCode) Text(code, color = SecondaryAccent, fontFamily = FontFamily.Monospace, fontSize = 17.sp)
                                TextButton(onClick = { revealCode = !revealCode }) {
                                    Text(if (revealCode) "Hide recovery code" else "Show recovery code")
                                }
                                if (android.os.Build.VERSION.SDK_INT >= 29) TextButton(onClick = {
                                    val clip = ClipData.newPlainText("Velo recovery code", code)
                                    clip.description.extras = PersistableBundle().apply {
                                        putBoolean("android.content.extra.IS_SENSITIVE", true)
                                    }
                                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                                }) { Text("Copy recovery code") }
                                Text("Save this code, then re-enter it below to confirm before turning on backup.", color = XTextPrimary)
                            }
                        }
                        if (folderProbe?.readable == true &&
                            ((current == RecoveryPage.RECOVER && folderProbe.containsBackups) ||
                                (current == RecoveryPage.SETUP && (existingCode || code.isNotEmpty())))) {
                            OutlinedTextField(value = input, onValueChange = { input = it.take(80) },
                                label = { Text(if (existingCode) "Folder’s recovery code" else "Re-enter the saved code") },
                                singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                            if (!ready && input.count { it.isLetterOrDigit() } >= 36) Text("Check your code", color = AccentText)
                        }
                    }
                    RecoveryPage.DISCONNECT -> Text(
                        "New Vault items won’t be backed up automatically. Existing backup files stay in their folder and still need the saved recovery code.",
                        color = XTextSecondary
                    )
                    RecoveryPage.ERASE -> Text("Erase ${pending?.displayName} from this phone permanently? Only a separate backup can bring it back.", color = XTextSecondary)
                    else -> Unit
                }
            }
        },
        confirmButton = {
            when (current) {
                RecoveryPage.TEACH_SETUP -> Button(onClick = { pick(false) }) { Text("Choose backup folder") }
                RecoveryPage.SETUP, RecoveryPage.RECOVER -> Button(enabled = ready, onClick = {
                    vm.manageBackups(selectedTree, input, current == RecoveryPage.RECOVER)
                    input = ""
                    revealCode = false
                    if (current == RecoveryPage.RECOVER) close()
                }) { Text(if (current == RecoveryPage.SETUP) "Enable & back up" else "Recover") }
                RecoveryPage.DISCONNECT -> TextButton(onClick = { close(); vm.disconnectBackup() }) {
                    Text("Turn off backup", color = XRedDanger)
                }
                RecoveryPage.ERASE -> TextButton(onClick = {
                    pending?.let(vm::eraseRemoved)
                    page = RecoveryPage.TRASH
                }) { Text("Erase permanently", color = XRedDanger) }
                else -> TextButton(onClick = ::close) { Text("Done") }
            }
        },
        dismissButton = {
            if (current != RecoveryPage.HOME && current != RecoveryPage.TRASH)
                TextButton(onClick = ::close) { Text("Cancel") }
        })
}
