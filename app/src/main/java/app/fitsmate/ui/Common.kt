package app.fitsmate.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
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
