package app.fitsmate.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fitsmate.core.FileKind
import app.fitsmate.core.RemoteEntry
import app.fitsmate.core.Session
import app.fitsmate.core.fileKindOf
import app.fitsmate.data.FitsImage
import coil.compose.AsyncImage
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreviewScreen(session: Session, entry: RemoteEntry, vm: ScopeViewModel) {
    val kind = fileKindOf(entry.name)
    var showHeader by remember(entry.path) { mutableStateOf(false) }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                if (kind == FileKind.FITS) IconButton(onClick = { showHeader = !showHeader }) { Icon(Icons.Outlined.Info, "FITS header") }
            },
        )
    }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
            when (kind) {
                FileKind.FITS -> FitsView(entry, vm, showHeader)
                FileKind.JPG, FileKind.PNG -> {
                    val file by produceState<Result<File>?>(null, entry.path) { value = runCatching { vm.cached(entry) } }
                    val f = file
                    when {
                        f == null -> Loading("Downloading ${formatBytes(entry.size)}…")
                        f.isFailure -> Text("Could not download: ${f.exceptionOrNull()?.message}")
                        else -> Zoomable { AsyncImage(f.getOrNull(), entry.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                    }
                }
                FileKind.JSON -> {
                    val text by produceState<String?>(null, entry.path) {
                        value = runCatching { vm.cached(entry).readText() }.getOrElse { "Could not read: ${it.message}" }
                    }
                    text?.let {
                        Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp))
                    } ?: Loading("Loading…")
                }
                else -> Text(
                    "No preview for ${kind.name.lowercase()} files yet. Copying them to your phone or drive comes in the next version.",
                    Modifier.padding(24.dp),
                )
            }
        }
    }
}

@Composable
private fun FitsView(entry: RemoteEntry, vm: ScopeViewModel, showHeader: Boolean) {
    val result by produceState<Result<FitsImage>?>(null, entry.path) { value = runCatching { vm.fits(entry) } }
    val r = result
    when {
        r == null -> Loading("Downloading ${formatBytes(entry.size)} and stretching…")
        r.isFailure -> Text("Could not open this FITS file: ${r.exceptionOrNull()?.message}", Modifier.padding(24.dp))
        showHeader -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
            r.getOrThrow().header.cards.forEach { c ->
                Text(
                    "${c.key.padEnd(8)} ${c.value ?: ""}${c.comment?.let { "  / $it" } ?: ""}",
                    fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        else -> {
            val img = r.getOrThrow()
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Auto-stretched preview, ${img.header.axis(1)} × ${img.header.axis(2)}", style = MaterialTheme.typography.bodySmall)
                Zoomable { Image(img.bitmap.asImageBitmap(), entry.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            }
        }
    }
}

@Composable
private fun Loading(label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator()
        Text(label, Modifier.padding(top = 12.dp))
    }
}

@Composable
fun ZoomableBox(content: @Composable () -> Unit) = Zoomable(content)

@Composable
private fun Zoomable(content: @Composable () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val state = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 8f)
        offset = if (scale == 1f) Offset.Zero else offset + pan
    }
    Box(
        Modifier.fillMaxSize().transformable(state).graphicsLayer {
            scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
        },
    ) { content() }
}
