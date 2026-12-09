package app.fitsmate.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

private fun Tab.icon(): ImageVector = when (this) {
    Tab.TELESCOPE -> Icons.Filled.Wifi
    Tab.STACK -> Icons.Filled.Layers
    Tab.ARCHIVE -> Icons.Filled.Computer
    Tab.SETTINGS -> Icons.Filled.Settings
}

/** The bottom bar: Telescope, Stack, Star Archive and Settings, one tap each. */
@Composable
fun FitsMateBottomBar(state: UiState, vm: ScopeViewModel) {
    val here = vm.tabOf(state)
    NavigationBar {
        for (t in Tab.entries) NavigationBarItem(
            selected = here == t, onClick = { vm.goTab(t) },
            icon = { Icon(t.icon(), t.label) },
            label = { Text(t.label, maxLines = 1) },
        )
    }
}

/** The Stack tab: stacking a night on the phone, and folders or FITS files already on it. */
@Composable
fun StackHomeScreen(state: UiState, vm: ScopeViewModel, onOpenFiles: () -> Unit) {
    val openFolder = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> if (uri != null) vm.openLocal(uri) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Stack", style = MaterialTheme.typography.headlineLarge)
        Text("Stack a night on the phone: open its nights (from the telescope under Telescope, or a phone or USB folder here), open a night, then tap Stack. " +
            "A night's page can also send its subs to the PC to make the full stack there.", style = MaterialTheme.typography.bodyMedium)
        Button(onClick = { vm.goTab(Tab.TELESCOPE) }, modifier = Modifier.fillMaxWidth()) { Text("Nights on the telescope") }
        OutlinedButton(onClick = { openFolder.launch(null) }, modifier = Modifier.fillMaxWidth()) { Text("Open a phone or USB folder") }
        OutlinedButton(onClick = onOpenFiles, modifier = Modifier.fillMaxWidth()) { Text("View FITS files (pick one or more)") }
        Text(app.fitsmate.core.FolderScheme.HELP, style = MaterialTheme.typography.bodySmall)
    }
}

/** Settings: the PC link, home WiFi sending, Picture settings, stacking options, updates and night mode. */
@Composable
fun SettingsScreen(state: UiState, vm: ScopeViewModel) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineLarge)
        ServerSection(state, vm)
        if (state.serverSet) Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = state.sendToPcLater, onCheckedChange = { vm.setSendToPcLater(it) })
            Text("Phone/USB copies: also send to the PC when back on home WiFi (it files and stacks them)", style = MaterialTheme.typography.bodyMedium)
        }
        HorizontalDivider()
        Text("Picture settings", style = MaterialTheme.typography.titleMedium)
        Text("Your signature, observatory logo and the info box for Final pictures. They are kept on the PC, so the phone and the PC use the same.",
            style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { vm.openPictureSettings() }, enabled = state.serverSet && !state.busy) { Text("⚙ Picture settings") }
        HorizontalDivider()
        Text("Stacking on the phone", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = state.gaiaDownload, onCheckedChange = { vm.setGaiaDownload(it) })
            Text("Download deeper Gaia stars for each stack (to magnitude 16, needs internet)", style = MaterialTheme.typography.bodyMedium)
        }
        Text("For small fields (long focal lengths, crops) or a field that would not plate solve. Each field downloads up to 2 MB once and is kept.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Night mode", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(checked = state.nightMode, onCheckedChange = { vm.toggleNight() })
        }
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Build ${app.fitsmate.BuildConfig.VERSION_CODE}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = vm::checkForUpdate) { Text("Check for update") }
        }
        state.update?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}
