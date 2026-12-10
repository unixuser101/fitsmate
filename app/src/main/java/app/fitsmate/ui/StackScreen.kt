package app.fitsmate.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import app.fitsmate.data.PhoneDownloads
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
    val addFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.addStackFolder(session, uri)
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.saveStack(session, uri)
    }
    val askStorage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.saveStackToDownloads(session)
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
                val total = vm.stackFrameCount(session)
                Text("$total frames (frames marked bad are left out). FitsMate subtracts the matching dark, debayers, aligns on the stars (field rotation included), normalises and weights each frame by its noise, then rejects outliers such as satellite trails, planes and hot pixels. Mosaic panels are found from the stars and joined into one image.")
                val others = vm.otherNights(session)
                if (others.isNotEmpty()) {
                    Text("Add other nights of ${session.title}", style = MaterialTheme.typography.titleSmall)
                    for (o in others) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = o.path in state.stackExtra, onCheckedChange = { vm.toggleStackExtra(o) }, enabled = !st.running)
                        Text(
                            (o.info.takenAt?.format(dateFormat) ?: o.name) + " · ${vm.stackFrames(o).size} frames" +
                                (o.info.exposureSeconds?.let { " · ${"%.0f".format(it)} s" } ?: ""),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Text("Each night gets its own matching dark. Different framing or rotation between nights is fine.", style = MaterialTheme.typography.bodySmall)
                }
                Text("Other telescopes or folders", style = MaterialTheme.typography.titleSmall)
                for (f in state.stackFolders) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${f.name}: ${f.frames} frames from ${f.sessions} session${if (f.sessions == 1) "" else "s"}" + if (f.darks > 0) ", darks matched" else "",
                        Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(onClick = { vm.removeStackFolder(f.id) }, enabled = !st.running) { Text("Remove") }
                }
                OutlinedButton(onClick = { addFolder.launch(null) }, enabled = !st.running && !state.busy) { Text("Add frames from a phone or USB folder…") }
                Text("To combine telescopes (Seestar, DWARF), copy the other scope's session to your phone or USB drive with FitsMate first, then add that folder here. Pixel scale, rotation and flipped sensors are matched from the stars, and each scope's brightness and colour are matched to this one.", style = MaterialTheme.typography.bodySmall)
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
                Text("Resolution", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (r in app.fitsmate.core.stack.Resolution.entries) {
                        FilterChip(selected = state.stackResolution == r, onClick = { vm.setStackResolution(r) }, enabled = !st.running, label = { Text(r.label) })
                    }
                }
                val res = state.stackResolution
                Text(when (res) {
                    app.fitsmate.core.stack.Resolution.AUTO -> "Full resolution where there is room, else half size."
                    app.fitsmate.core.stack.Resolution.HALF -> "One pixel per 2×2 colour cell: half the width and height. Fastest, but softer."
                    app.fitsmate.core.stack.Resolution.FULL -> "Every sensor pixel, interpolated as Siril and DeepSkyStacker do. Sharper stars; slower."
                    app.fitsmate.core.stack.Resolution.DRIZZLE -> "Bayer drizzle at twice the sensor's size: the sharpest, for 50+ subs that moved a little between them. Noisier with few subs."
                }, style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = state.removeGradient, onCheckedChange = { vm.setRemoveGradient(it) }, enabled = !st.running)
                    Text("Remove gradients (light pollution, moon, vignetting) and make the sky neutral grey", style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = state.colourCalibrate, onCheckedChange = { vm.setColourCalibrate(it) }, enabled = !st.running)
                    Text("Calibrate colours on the stars (Gaia catalogue colours, needs plate solving)", style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = state.gaiaDownload, onCheckedChange = { vm.setGaiaDownload(it) }, enabled = !st.running)
                    Text("Download deeper Gaia stars for each stack (to magnitude 16, needs internet)", style = MaterialTheme.typography.bodySmall)
                }
                Text("The built-in catalogue (to magnitude 12.5) solves fields of about 1° and wider: smart telescopes, and refractors up to about 400 mm with a typical camera. Turn this on for smaller fields (long focal lengths, small sensors or crops), for a field that would not plate solve, or for finer colour calibration on many more stars, each with Gaia's own colour. Each field downloads up to 2 MB once from ESA's Gaia archive (or CDS) and is kept for next time; without internet the built-in catalogue is used.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (st.running) {
                    val p = st.progress
                    Text((if (st.nights > 1) "${st.nights} nights, ${st.frames} frames. " else "") + (p?.toString() ?: "Starting…"))
                    if (p != null && p.total > 0) LinearProgressIndicator(progress = { (p.done.toFloat() / p.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    st.darkName?.let { Text("Dark: $it", style = MaterialTheme.typography.bodySmall) }
                    st.flatName?.let { Text("Flats: $it", style = MaterialTheme.typography.bodySmall) }
                    st.live?.let { bmp ->
                        Image(bmp.asImageBitmap(), "Live stack", Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height), contentScale = ContentScale.Fit)
                        st.liveCaption?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                    Text("Keep FitsMate open; the screen stays on while stacking.", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { vm.cancelStack() }) { Text("Cancel") }
                } else {
                    st.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(onClick = { vm.startStack(session) }, enabled = total >= 2) { Text("Start stacking") }
                    OutlinedButton(onClick = { vm.startStack(session, comet = true) }, enabled = total >= 3) { Text("☄ Stack comet") }
                    Text("Stack comet: for a comet that moves against the stars. Finds the comet and follows it through the subs by their capture times, stacks on the stars and on the comet, then puts the sharp comet back on the sharp stars.", style = MaterialTheme.typography.bodySmall)
                }
            } else {
                st.preview?.let { bmp ->
                    ZoomableBox {
                        Image(bmp.asImageBitmap(), "Stacked image", Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height), contentScale = ContentScale.Fit)
                    }
                }
                Text("Stacked ${r.stacked} frames" + (if (st.nights > 1) " from ${st.nights} nights" else "") + ", %.0f s total exposure, ${r.width}×${r.height}.".format(r.totalExposure))
                if (r.scopes > 1) Text("Combined ${r.scopes} telescopes or setups, at the finest pixel scale.", style = MaterialTheme.typography.titleSmall)
                if (r.isMosaic) Text("Mosaic: ${r.panels} panel group${if (r.panels == 1) "" else "s"} joined, %.1f× the area of one frame.".format(r.width.toDouble() * r.height / (r.frameWidth * r.frameHeight)), style = MaterialTheme.typography.titleSmall)
                r.comet?.let { k ->
                    Text(if (k.found) "☄ Comet stack: comet and stars both sharp" else "☄ Comet not found", style = MaterialTheme.typography.titleSmall, color = if (k.found) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    if (k.found) Text("Saving also writes the comet only (stars removed) and the stars only (comet removed).", style = MaterialTheme.typography.bodySmall)
                }
                Text("Method: ${r.method.label}", style = MaterialTheme.typography.titleSmall)
                Text(r.reason)
                for (t in r.trials) Text("• ${t.method.label}: noise %.2f, rejected %.2f%%".format(t.noise, t.rejectedPercent), style = MaterialTheme.typography.bodySmall)
                Text("Pixels rejected overall: %.2f%%".format(r.rejectedPercent), style = MaterialTheme.typography.bodySmall)
                Text(st.darkName?.let { "Darks subtracted: $it" } ?: "No matching dark was found, so none was subtracted.", style = MaterialTheme.typography.bodySmall)
                Text(st.flatName?.let { "Flats applied: $it" } ?: "No flats beside the lights, so no flat correction.", style = MaterialTheme.typography.bodySmall)
                Text(r.wcs?.let { w -> "On the sky: " + (r.fieldObjects.take(5).joinToString(", ").ifEmpty { "no catalogued objects" }) + " (plate solved, %.2f″ per pixel, saved in the FITS)".format(w.scaleArcsec) } ?: "Not plate solved (see the log).", style = MaterialTheme.typography.bodySmall)
                if (r.colourStars > 0) Text("Colours calibrated on ${r.colourStars} catalogue stars.", style = MaterialTheme.typography.bodySmall)
                if (r.skipped.isNotEmpty()) Text("Left out: " + r.skipped.joinToString("; "), style = MaterialTheme.typography.bodySmall)
                Text("Saved as a 32-bit FITS (for Siril, PixInsight, etc.) and a stretched JPG.", style = MaterialTheme.typography.bodySmall)
                st.savedTo?.let { Text("Saved to $it.", color = MaterialTheme.colorScheme.primary) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        if (PhoneDownloads.needsPermission && ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                            askStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        else vm.saveStackToDownloads(session)
                    }) { Text("Save to Downloads") }
                    OutlinedButton(onClick = { vm.stackFitsFile(session) { f -> PhoneDownloads.openWith(context, f) } }) { Text("Open FITS in…") }
                }
                Text("Save to Downloads puts the FITS and JPG in Downloads/FitsMate, where FITS and astro processing apps can find them. Open FITS in… hands the FITS straight to another app.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { pickFolder.launch(vm.savedDestination()) }) { Text("Save to folder") }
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
                if (state.serverSet) {
                    OutlinedButton(onClick = { vm.sendStackToServer(session) }) { Text("Send subs and stack to PC for full processing") }
                    Text("The PC files the subs into the Star Archive and makes the full stack; this stack goes beside it as a preview.", style = MaterialTheme.typography.bodySmall)
                }
                st.sentToPc?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                OutlinedButton(onClick = { vm.openStack(session) }) { Text("Stack again") }
            }
        }
    }
}
