package app.fitsmate.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fitsmate.core.FtpScopeClient

@Composable
fun ConnectScreen(state: UiState, vm: ScopeViewModel, onOpenFiles: () -> Unit) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("FitsMate", style = MaterialTheme.typography.headlineLarge)
        Text("Browse, copy and move files from your DWARF mini or ZWO Seestar.", style = MaterialTheme.typography.bodyLarge)
        DriveQueueCard(vm)
        Text(
            "Turn on the telescope, wait for it to start up, and close its own app (DWARFLAB or Seestar).\n\n" +
                "Station mode: stay on the WiFi the scope joined, or turn on your hotspot if the scope uses it, and tap Find my telescope.\n\n" +
                "Telescope's own WiFi: join its network (DWARF… password DWARF_12345678, Seestar S50_… password 12345678, unless you changed them), pick the telescope below and tap Connect.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Button(onClick = vm::findScopes, enabled = state.scanProgress == null && !state.busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (state.scanProgress != null) "Searching this WiFi… ${(state.scanProgress * 100).toInt()}%" else "Find my telescope")
        }
        state.scanProgress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
        state.scanResults?.let { results ->
            if (results.isEmpty()) {
                Text("No telescope found on this WiFi. Check the scope is in station mode on the same network, or use its own WiFi.",
                    style = MaterialTheme.typography.bodySmall)
            }
            results.forEach { f ->
                OutlinedButton(onClick = { vm.connectTo(f.host) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (f.brand != null) "${f.brand} at ${f.host}" else "File server at ${f.host} (not sure it's a telescope)")
                }
            }
        }
        OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }) {
            Text("Open WiFi settings")
        }
        Text("Or connect by address:", style = MaterialTheme.typography.labelLarge)
        androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.FilterChip(
                selected = state.host == FtpScopeClient.DEFAULT_HOST,
                onClick = { vm.setHost(FtpScopeClient.DEFAULT_HOST) },
                label = { Text("DWARF") },
            )
            androidx.compose.material3.FilterChip(
                selected = state.host == app.fitsmate.core.SmbScopeClient.DEFAULT_HOST,
                onClick = { vm.setHost(app.fitsmate.core.SmbScopeClient.DEFAULT_HOST) },
                label = { Text("Seestar") },
            )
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
        ServerSection(state, vm)
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = vm::toggleNight) { Text(if (state.nightMode) "Night mode: on" else "Night mode: off") }
        val openFolder = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree(),
        ) { uri -> if (uri != null) vm.openLocal(uri) }
        OutlinedButton(onClick = { openFolder.launch(null) }, modifier = Modifier.fillMaxWidth()) {
            Text("Open a phone or USB folder (review copies)")
        }
        OutlinedButton(onClick = onOpenFiles, modifier = Modifier.fillMaxWidth()) {
            Text("View FITS files (pick one or more)")
        }
        Text(app.fitsmate.core.FolderScheme.HELP, style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = vm::checkForUpdate) { Text("Check for update") }
        Text("Build ${app.fitsmate.BuildConfig.VERSION_CODE}", style = MaterialTheme.typography.bodySmall)
        state.update?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}

/** The PC running FitsMate as the Star Archive server: its address and pass code, and its page. */
@Composable
private fun ServerSection(state: UiState, vm: ScopeViewModel) {
    var address by androidx.compose.runtime.remember(state.serverAddress) { androidx.compose.runtime.mutableStateOf(state.serverAddress) }
    var key by androidx.compose.runtime.remember(state.serverKey) { androidx.compose.runtime.mutableStateOf(state.serverKey) }
    androidx.compose.material3.HorizontalDivider()
    Text("Star Archive on PC", style = MaterialTheme.typography.titleMedium)
    Text(
        "Send subs to your archive on the PC and stack there. In FitsMate on the PC, turn on Star Archive server and type the address and pass code it shows. " +
            "Works on your home WiFi, or from anywhere with Tailscale on (use the PC's Tailscale name or 100.x address).",
        style = MaterialTheme.typography.bodySmall,
    )
    OutlinedTextField(address, { address = it }, label = { Text("PC address, e.g. 192.168.1.20:8642") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(key, { key = it }, label = { Text("Pass code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { vm.setServer(address, key); vm.openServer() }, enabled = address.isNotBlank() && key.isNotBlank() && !state.busy, modifier = Modifier.weight(1f)) {
            Text("Open Star Archive")
        }
        OutlinedButton(onClick = { vm.setServer(address, key); vm.openServer(show = false) }, enabled = address.isNotBlank() && key.isNotBlank() && !state.busy) { Text("Test") }
    }
    state.serverCheck?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (state.serverSet) Text("To send subs: connect your telescope (or open a phone or USB folder), select nights, then choose Star Archive on PC.", style = MaterialTheme.typography.bodySmall)
}
