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
import com.vlcxplayer.app.ui.theme.*

private enum class RecoveryPage { HOME, SETUP, RECOVER, TRASH, ERASE, DISCONNECT }

@Composable
internal fun VaultRecoveryPanel(items: List<VaultVideoEntity>, vm: LibraryViewModel = viewModel()) {
    val context = LocalContext.current
    val manager = vm.backups
    val enabled by manager.enabled.collectAsState()
    val health by manager.health.collectAsState()
    val setupCandidate by vm.pendingVaultBackupSetup.collectAsState()
    LaunchedEffect(enabled) { if (enabled) vm.checkBackupFolderHealth() }
    val ids by manager.checkedIds.collectAsState()
    val progress by manager.progress.collectAsState()
    val message by manager.message.collectAsState()
    val alreadyInTrash by manager.alreadyInTrashIds.collectAsState()
    val trash by vm.trash.collectAsState(initial = emptyList())
    val all = items + trash
    val verified = all.count { it.id in ids }
    val accent = if (enabled && verified == all.size) SecondaryAccent else AccentText
    val status = when {
        !enabled -> "Backup off • originals kept"
        health.available == false -> "Backup folder unavailable • originals kept"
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
    var useExistingCode by remember { mutableStateOf(false) }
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
                useExistingCode = false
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
        useExistingCode = false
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
        AlertDialog(onDismissRequest = { if (progress == null) manager.message.value = null },
            properties = secure, containerColor = surface,
            title = { Text("Vault backup", color = XTextPrimary) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (progress != null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = SecondaryAccent)
                Text(progress ?: message.orEmpty(), color = XTextSecondary)
                if (progress == null && trash.any { it.id in alreadyInTrash }) {
                    Text("Matching items in Vault trash stay there until you restore them.", color = XTextSecondary)
                }
            } },
            confirmButton = {
                if (progress == null && trash.any { it.id in alreadyInTrash }) {
                    TextButton(onClick = {
                        manager.message.value = null
                        page = RecoveryPage.TRASH
                    }) { Text("Open Vault trash") }
                } else if (progress == null) {
                    TextButton(onClick = { manager.message.value = null }) { Text("Done") }
                }
            },
            dismissButton = {
                if (progress == null && trash.any { it.id in alreadyInTrash }) {
                    TextButton(onClick = { manager.message.value = null }) { Text("Done") }
                }
            })
        return
    }
    val current = page ?: return
    val validCode = current in setOf(RecoveryPage.SETUP, RecoveryPage.RECOVER) &&
        remember(input) { runCatching { VaultArchive.parseCode(input).fill(0) }.isSuccess }
    val selectedTree = if (current == RecoveryPage.SETUP) setupCandidate?.folder else folder
    val ready = validCode && selectedTree != null &&
        (current == RecoveryPage.RECOVER || useExistingCode ||
            input.filter { it.isLetterOrDigit() }.equals(code.replace("-", ""), true))
    AlertDialog(onDismissRequest = ::close, properties = secure, containerColor = surface,
        title = { Text(when (current) {
            RecoveryPage.HOME -> "Backup & recovery"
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
                        Text("Choose a dedicated folder. Velo backs up existing files, trash and future imports. Deleting a local item never deletes a backup.", color = XTextSecondary)
                        Text("For phone loss, keep the folder on a separate drive or sync it off-device. Check that sync finishes. Store the code separately.", color = XTextPrimary)
                        if (enabled) {
                            Text("Folder: ${health.folderName ?: "Selected backup folder"}", color = XTextPrimary)
                            val last = health.lastVerifiedAtMs
                            Text(if (last > 0) "Last verification: " + java.text.DateFormat.getDateTimeInstance(
                                java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT
                            ).format(java.util.Date(last)) else "No verification date recorded yet.", color = XTextSecondary)
                            Text("$verified of ${all.size} Vault items verified, including Trash.", color = XTextSecondary)
                            if (health.available == false) {
                                Text("Velo can’t access the selected folder. Reconnect its drive or choose the same folder again. Keep your originals.", color = XRedDanger)
                            }
                            Button(onClick = { close(); vm.manageBackups(null, null, false) }, modifier = Modifier.fillMaxWidth()) { Text("Back up & verify") }
                            TextButton(onClick = { page = RecoveryPage.DISCONNECT }) { Text("Turn off automatic backup") }
                            Text("Your current folder stays active until the new folder verifies. Old backups still need their original code.", color = XTextSecondary)
                        }
                        OutlinedButton(onClick = { pick(false) }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (enabled) "Change backup folder" else "Set up automatic backup")
                        }
                        OutlinedButton(onClick = { pick(true) }, modifier = Modifier.fillMaxWidth()) { Text("Recover from folder") }
                    }
                    RecoveryPage.SETUP, RecoveryPage.RECOVER -> {
                        if (current == RecoveryPage.SETUP) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    useExistingCode = !useExistingCode
                                    input = ""
                                }
                            ) {
                                Checkbox(checked = useExistingCode, onCheckedChange = null)
                                Text("This folder already has a recovery code", color = XTextPrimary)
                            }
                            if (useExistingCode) {
                                Text("Enter the folder’s original code. Velo checks existing encrypted copies and verifies the current Vault before switching. It does not erase or restore existing backup files.", color = XTextSecondary)
                            } else {
                                Text("For a new folder, save this code in a password manager. Anyone with the code and backup can open your files. Your PIN cannot replace it.", color = XTextSecondary)
                                Text(code, color = SecondaryAccent, fontFamily = FontFamily.Monospace, fontSize = 17.sp)
                                if (android.os.Build.VERSION.SDK_INT >= 29) TextButton(enabled = code.isNotEmpty(), onClick = {
                                    val clip = ClipData.newPlainText("Velo recovery code", code)
                                    clip.description.extras = PersistableBundle().apply {
                                        putBoolean("android.content.extra.IS_SENSITIVE", true)
                                    }
                                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                                }) { Text("Copy recovery code") }
                                Text("Enter the saved code below to confirm. Keep it even if the first verification fails; you can retry this folder with that same code.", color = XTextPrimary)
                            }
                        } else {
                            Text("Enter the recovery code for this folder. Files are added to the current vault. Existing items are kept. Set up automatic backup separately on a new phone.", color = XTextSecondary)
                        }
                        OutlinedTextField(value = input, onValueChange = { input = it.take(80) },
                            label = { Text("Recovery code") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                        if (!ready && input.count { it.isLetterOrDigit() } >= 36) Text("Check your code", color = AccentText)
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
                RecoveryPage.SETUP, RecoveryPage.RECOVER -> Button(enabled = ready, onClick = {
                    vm.manageBackups(selectedTree, input, current == RecoveryPage.RECOVER)
                    close()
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
