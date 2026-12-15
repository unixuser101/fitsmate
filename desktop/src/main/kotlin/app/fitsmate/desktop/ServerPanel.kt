package app.fitsmate.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Turns the Star Archive server on and off, and shows the address and pass code to type on the phone. */
@Composable
fun ServerPanel(state: AppState) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Star Archive server", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Switch(checked = state.serverOn, onCheckedChange = { state.setServer(it) }, enabled = state.libraryRoot != null || state.serverOn)
            }
            Text(
                "Lets the FitsMate phone app (or a browser) upload subs into your archive, see the Library and stack, over your home WiFi " +
                    "or Tailscale. Leave FitsMate open on this PC" + (if (state.canStartWithWindows) " (or let it start with Windows, below)." else "."),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(state.stackUploads, { state.chooseStackUploads(it) })
                Text("Stack each night the phone uploads, once it is filed into the archive", style = MaterialTheme.typography.bodySmall)
            }
            if (state.libraryRoot == null) Text("Open your archive in the Library first; uploads are filed into it.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            var port by remember(state.serverPort) { mutableStateOf(state.serverPort.toString()) }
            var menu by remember { mutableStateOf(false) }
            val addresses = state.serverAddresses()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Port") }, singleLine = true, modifier = Modifier.width(110.dp))
                if (port.toIntOrNull()?.takeIf { it in 1024..65535 } != null && port.toInt() != state.serverPort)
                    TextButton(onClick = { state.setServer(state.serverOn, port = port.toInt()) }) { Text("Use port $port") }
                Column {
                    OutlinedButton(onClick = { menu = true }) {
                        Text("Listen on: " + (state.serverBind.ifEmpty { "all networks" }))
                    }
                    DropdownMenu(menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("All networks (home WiFi and Tailscale)") }, onClick = { menu = false; state.setServer(state.serverOn, bind = "") })
                        for ((ip, name) in addresses) DropdownMenuItem(text = { Text("$ip  ($name)") }, onClick = { menu = false; state.setServer(state.serverOn, bind = ip) })
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Pass code:")
                SelectionContainer { Text(state.serverKey, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold) }
                TextButton(onClick = { state.newServerKey() }) { Text("New pass code") }
            }
            state.serverStatus?.let { s ->
                Text(s, color = if (state.server.running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (state.server.running) {
                Text("On the phone (FitsMate › Star Archive on PC) or in a browser, use:", style = MaterialTheme.typography.bodySmall)
                SelectionContainer {
                    Column {
                        val shown = if (state.serverBind.isEmpty()) addresses else addresses.filter { it.first == state.serverBind }.ifEmpty { listOf(state.serverBind to "") }
                        for ((ip, name) in shown) Text("http://$ip:${state.serverPort}" + (if (name.isNotEmpty()) "   ($name)" else ""), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text("Or open this link (with the pass code in it) and bookmark it:", style = MaterialTheme.typography.bodySmall)
                SelectionContainer {
                    val ip = state.serverBind.ifEmpty { addresses.firstOrNull { it.second != "Tailscale" }?.first ?: addresses.firstOrNull()?.first ?: "localhost" }
                    Text("http://$ip:${state.serverPort}/?key=${state.serverKey}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
                Text("If Windows asks whether FitsMate may use the network, allow Private networks.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { state.browse("http://${state.serverBind.ifEmpty { "localhost" }}:${state.serverPort}/") }) { Text("Open in browser") }
                }
            }
            state.serverActivity?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}
