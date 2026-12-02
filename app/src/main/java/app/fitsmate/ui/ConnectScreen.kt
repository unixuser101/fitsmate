package app.fitsmate.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
fun ConnectScreen(state: UiState, vm: ScopeViewModel) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("FitsMate", style = MaterialTheme.typography.headlineLarge)
        Text("Browse and preview your DWARF mini's files over WiFi.", style = MaterialTheme.typography.bodyLarge)
        Text(
            "1. Turn on the telescope and wait for it to finish starting up.\n" +
                "2. Join its WiFi network (named DWARF…, password DWARF_12345678 unless you changed it).\n" +
                "3. Close the DWARFLAB app so it is not using the connection, then tap Connect.",
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }) {
            Text("Open WiFi settings")
        }
        OutlinedTextField(
            value = state.host,
            onValueChange = vm::setHost,
            label = { Text("Telescope address") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = vm::connect, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (state.busy) "Connecting and reading folders…" else "Connect")
        }
        if (state.busy) CircularProgressIndicator()
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = vm::toggleNight) { Text(if (state.nightMode) "Night mode: on" else "Night mode: off") }
        OutlinedButton(onClick = vm::checkForUpdate) { Text("Check for update") }
        Text("Build ${app.fitsmate.BuildConfig.VERSION_CODE}", style = MaterialTheme.typography.bodySmall)
        state.update?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}
