package app.fitsmate.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fitsmate.core.RemoteEntry
import coil.compose.AsyncImage
import java.io.File
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Loads a remote image through the download cache and shows it. */
@Composable
fun RemoteImage(entry: RemoteEntry?, vm: ScopeViewModel, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Crop) {
    val file by produceState<Result<File>?>(null, entry?.path) {
        value = entry?.let { runCatching { vm.cached(it) } }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val f = file
        when {
            entry == null || f?.isFailure == true -> Icon(Icons.Outlined.BrokenImage, contentDescription = null)
            f == null -> CircularProgressIndicator()
            else -> AsyncImage(model = f.getOrNull(), contentDescription = entry.name, contentScale = contentScale, modifier = Modifier.fillMaxSize())
        }
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var v = bytes.toDouble() / 1024
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return String.format(Locale.US, if (v < 10) "%.1f %s" else "%.0f %s", v, units[i])
}

val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())

val dateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.getDefault())

fun formatExposure(seconds: Double): String =
    if (seconds >= 1 && seconds == Math.floor(seconds)) "${seconds.toInt()}s" else "${seconds}s"

/** Folders waiting to go to Google Drive, with the upload's status. Hidden when there are none. */
@Composable
fun DriveQueueCard(vm: ScopeViewModel, modifier: Modifier = Modifier) {
    val count by vm.queueCount.collectAsStateWithLifecycle()
    val status by vm.uploadStatus.collectAsStateWithLifecycle()
    if (count == 0 && status == null) return
    androidx.compose.material3.Card(modifier.fillMaxWidth()) {
        androidx.compose.foundation.layout.Column(Modifier.padding(12.dp)) {
            Text(
                if (count > 0) "Waiting for Google Drive: $count folder${if (count == 1) "" else "s"}" else "Google Drive",
                style = MaterialTheme.typography.titleSmall,
            )
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (count > 0) androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.Button(onClick = vm::uploadNow) { Text("Upload now") }
                androidx.compose.material3.TextButton(onClick = vm::cancelQueue) { Text("Cancel") }
            }
        }
    }
}
