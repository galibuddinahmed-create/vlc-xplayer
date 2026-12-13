package com.vlcxplayer.app.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun VaultUnavailableNotice() {
    Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Vault couldn't open safely", style = MaterialTheme.typography.headlineSmall)
        Text("Your encrypted files were kept. Public videos are still available.")
        Text("Restore adds files to an unlocked Vault. If this Vault can’t be unlocked, Velo won’t replace it or create a second one here.")
        Text("Keep your backup folder and recovery code. Don’t clear Velo’s storage or uninstall it.")
    }
}
