package com.vlcxplayer.app.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import android.net.Uri
import android.view.WindowManager
import com.vlcxplayer.app.MainActivity

@Composable
internal fun SameDeviceVaultRecovery(
    required: Boolean,
    onBack: () -> Unit = {},
    vm: LibraryViewModel = viewModel()
) {
    val activity = LocalContext.current as? MainActivity
    DisposableEffect(activity) {
        val window = activity?.window
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val added = window != null && (window.attributes.flags and flag) == 0
        if (added) window?.addFlags(flag)
        onDispose { if (added) window?.clearFlags(flag) }
    }
    var tree: Uri? by remember { mutableStateOf(null) }
    var code by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { selected ->
        if (selected != null) {
            tree = selected
            result = null
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Recover Vault on this phone", style = MaterialTheme.typography.headlineSmall)
        Text(if (required) "This Vault can't be opened safely. Public videos still work. Velo will keep the old encrypted files, key and index untouched."
            else "This does not reset your old PIN. Velo will open a separate Vault from the backup and keep the previous encrypted files, key and index untouched.")
        Text("Choose the folder containing your .velo backups and enter the recovery code you saved. It is the password for your backup. Choose a new PIN to open the recovered Vault on this phone.")
        Text("If you do not have the recovery code, Velo cannot reset it. Do not clear storage or uninstall to try again.")
        Button(
            enabled = !busy,
            onClick = { activity?.pickingVaultFolder(); picker.launch(tree) }
        ) { Text(if (tree == null) "Choose backup folder" else "Change selected backup folder") }
        if (tree != null) {
            OutlinedTextField(code, { code = it.take(80) }, label = { Text("Recovery code") },
                enabled = !busy, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(pin, { pin = it.filter { digit -> digit in '0'..'9' }.take(4) }, label = { Text("New 4-digit PIN") },
                enabled = !busy, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(confirmPin, { confirmPin = it.filter { digit -> digit in '0'..'9' }.take(4) }, label = { Text("Re-enter new PIN") },
                enabled = !busy, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())
            Button(
                enabled = !busy && pin.length == 4 && pin == confirmPin && code.isNotBlank(),
                onClick = {
                    val selected = tree ?: return@Button
                    busy = true
                    result = null
                    vm.recoverVaultOnDevice(selected, pin, code) { restored, _ ->
                        busy = false
                        if (restored > 0) {
                            code = ""; pin = ""; confirmPin = ""
                        } else result = "Nothing was restored. Check the recovery code, folder access, and free space, then retry. The old Vault and backups were kept."
                    }
                }
            ) { Text("Verify and restore") }
        }
        if (!required && !busy) TextButton(onClick = onBack) { Text("Back to PIN") }
        if (busy) {
            CircularProgressIndicator()
            Text("Checking and restoring backups. Keep Velo open.")
        }
        result?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
