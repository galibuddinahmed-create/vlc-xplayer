package com.vlcxplayer.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.vlcxplayer.app.data.local.StorageArea
import com.vlcxplayer.app.data.local.StorageFailure
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Activities are allowed to construct their view models and data writers only after this gate. */
internal class StartupStorageGate(private val activity: ComponentActivity) {
    var ready = false
        private set

    private var attempt: Job? = null
    private val pendingResults = mutableListOf<() -> Unit>()

    /** Includes ActivityResult delivery after process recreation, before the first data read finishes. */
    fun whenReady(action: () -> Unit) {
        if (ready) action() else pendingResults.add(action)
    }

    fun start(onReady: () -> Unit) {
        val app = activity.application as XPlayerApplication
        var failure: StorageFailure? by mutableStateOf(null)
        fun check() {
            if (attempt?.isActive == true) return
            failure = null
            attempt = activity.lifecycleScope.launch {
                val problem = app.verifyStorage()
                if (problem == null) {
                    ready = true
                    onReady()
                    val results = pendingResults.toList()
                    pendingResults.clear()
                    results.forEach { if (ready && !activity.isFinishing) it() }
                    // If a native callback subsequently detects corruption, tear down UI
                    // and cancel its scopes before allowing another action.
                    app.storageFailure.filterNotNull().first()
                    ready = false
                    app.vaultRepository.lock()
                    if (!activity.isFinishing && !activity.isDestroyed) activity.recreate()
                } else failure = problem
            }
        }

        activity.setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp, androidx.compose.ui.Alignment.CenterVertically)
                    ) {
                        val problem = failure
                        if (problem == null) {
                            CircularProgressIndicator()
                            Text("Checking Velo storage…")
                        } else {
                            Text("Velo storage is locked", style = MaterialTheme.typography.headlineSmall)
                            Text(
                                if (problem.area == StorageArea.SETTINGS) "Velo couldn't read its saved settings and Vault key."
                                else "Velo couldn't open or validate its media and Vault database."
                            )
                            Text("Velo did not reset its data. Do not clear app storage or uninstall this copy.")
                            Text("If you have a verified encrypted Vault backup, use its recovery code to restore on a separate device. Keep this installation untouched.")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!problem.corruption) Button(onClick = { check() }) { Text("Retry") }
                                TextButton(onClick = { activity.finish() }) { Text("Close") }
                            }
                        }
                    }
                }
            }
        }
        check()
    }
}
