package app.fitsmate.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.fitsmate.core.Session
import app.fitsmate.core.stack.RejectMethod

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StackScreen(session: Session, state: UiState, vm: ScopeViewModel) {
    val st = state.stack
    val context = LocalContext.current
    val view = LocalView.current
    DisposableEffect(st.running) {
        view.keepScreenOn = st.running
        onDispose { view.keepScreenOn = false }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.saveStack(session, uri)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Stack ${session.title}") },
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val r = st.result
            if (r == null) {
                Text("${st.frames} frames (frames marked bad are left out). FitsMate subtracts the matching dark, debayers, aligns on the stars (field rotation included), normalises and weights each frame by its noise, then rejects outliers such as satellite trails, planes and hot pixels.")
                Text("Rejection method", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in RejectMethod.entries) {
                        FilterChip(
                            selected = state.stackMethod == m,
                            onClick = { vm.setStackMethod(m) },
                            enabled = !st.running,
                            label = { Text(when (m) { RejectMethod.AUTO -> "Auto"; RejectMethod.WINSORIZED -> "Winsorized"; RejectMethod.GESDT -> "Gen. ESD" }) },
                        )
                    }
                }
                Text(
                    when (state.stackMethod) {
                        RejectMethod.AUTO -> "Test-stacks sample strips with both methods and uses the one with lower noise, unless Generalized ESD throws away much more data for no real gain. Under 15 frames it uses Winsorized."
                        RejectMethod.WINSORIZED -> "Robust and safe for any number of frames. Best for small and medium stacks."
                        RejectMethod.GESDT -> "A statistical outlier test that suits large stacks (50+ frames)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                if (st.running) {
                    val p = st.progress
                    Text(p?.let { "${it.stage} ${if (it.total > 1) "${it.done + 1} of ${it.total}" else ""}" } ?: "Starting…")
                    if (p != null && p.total > 0) LinearProgressIndicator(progress = { (p.done.toFloat() / p.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    st.darkName?.let { Text("Dark: $it", style = MaterialTheme.typography.bodySmall) }
                    Text("Keep FitsMate open; the screen stays on while stacking.", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { vm.cancelStack() }) { Text("Cancel") }
                } else {
                    st.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(onClick = { vm.startStack(session) }, enabled = st.frames >= 2) { Text("Start stacking") }
                }
            } else {
                st.preview?.let { bmp ->
                    ZoomableBox {
                        Image(bmp.asImageBitmap(), "Stacked image", Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height), contentScale = ContentScale.Fit)
                    }
                }
                Text("Stacked ${r.stacked} frames, %.0f s total exposure, ${r.width}×${r.height}.".format(r.totalExposure))
                Text("Method: ${r.method.label}", style = MaterialTheme.typography.titleSmall)
                Text(r.reason)
                for (t in r.trials) Text("• ${t.method.label}: noise %.2f, rejected %.2f%%".format(t.noise, t.rejectedPercent), style = MaterialTheme.typography.bodySmall)
                Text("Pixels rejected overall: %.2f%%".format(r.rejectedPercent), style = MaterialTheme.typography.bodySmall)
                Text(st.darkName?.let { "Dark subtracted: $it" } ?: "No matching dark was found, so none was subtracted.", style = MaterialTheme.typography.bodySmall)
                if (r.skipped.isNotEmpty()) Text("Left out: " + r.skipped.joinToString("; "), style = MaterialTheme.typography.bodySmall)
                Text("Saved as a 32-bit FITS (for Siril, PixInsight, etc.) and a stretched JPG.", style = MaterialTheme.typography.bodySmall)
                st.savedTo?.let { Text("Saved to $it.", color = MaterialTheme.colorScheme.primary) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { pickFolder.launch(vm.savedDestination()) }) { Text("Save to folder") }
                    OutlinedButton(onClick = {
                        vm.shareStack(session) { files ->
                            val uris = ArrayList(files.map { FileProvider.getUriForFile(context, "app.fitsmate.files", it) })
                            val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                                type = "*/*"
                                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(send, "Share stack"))
                        }
                    }) { Text("Share") }
                }
                OutlinedButton(onClick = { vm.openStack(session) }) { Text("Stack again") }
            }
        }
    }
}
