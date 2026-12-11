package app.fitsmate.ui

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import app.fitsmate.data.ArchiveServerClient

/**
 * The Star Archive's own page from FitsMate on the PC: the Library, ticking nights and stacking,
 * and the finished stacks. The pass code goes in as the page's cookie, so no login is shown.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ServerScreen(state: UiState, vm: ScopeViewModel) {
    val base = ArchiveServerClient.normalise(state.serverAddress)
    var web by remember { mutableStateOf<WebView?>(null) }
    // The page's file inputs (a signature picture): Android's picker, answered back to the page.
    val pending = remember { arrayOfNulls<android.webkit.ValueCallback<Array<Uri>>>(1) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        pending[0]?.onReceiveValue(uri?.let { arrayOf(it) } ?: emptyArray()); pending[0] = null
    }
    BackHandler { val w = web; if (w != null && w.canGoBack()) w.goBack() else vm.back() }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        TopAppBar(
            title = { Text("Star Archive on PC") },
            navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                IconButton(onClick = { if (state.archiveConn == ArchiveConn.Open && web != null) web?.reload() else vm.openServer() }) { Icon(Icons.Filled.Refresh, "Reload") }
                IconButton(onClick = { vm.openConnectionSettings() }) { Icon(Icons.Filled.Settings, "Connection settings") }
            },
        )
        if (state.archiveConn != ArchiveConn.Open) {
            ArchiveStatus(state, vm, base)
            return@Column
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val cookies = CookieManager.getInstance()
                val cookie = "fitsmate_key=" + java.net.URLEncoder.encode(state.serverKey, "UTF-8") + "; Path=/"
                cookies.setCookie(base, cookie)
                cookies.flush()
                WebView(ctx).apply {
                    // Fill the screen: a wrap-content WebView reports a zero-height viewport (CSS vh), so pictures drew at zero height.
                    layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    // Pinch to zoom into a Final picture.
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    settings.userAgentString = settings.userAgentString + " FitsMateApp"
                    webViewClient = object : WebViewClient() {
                        // The page itself not loading (the PC went away after the check): the same Retry and Connection settings.
                        override fun onReceivedError(view: WebView?, request: android.webkit.WebResourceRequest?, error: android.webkit.WebResourceError?) {
                            if (request?.isForMainFrame == true) vm.serverPageFailed(error?.description?.toString() ?: "no answer")
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onShowFileChooser(view: WebView?, callback: android.webkit.ValueCallback<Array<Uri>>?, params: FileChooserParams?): Boolean {
                            pending[0]?.onReceiveValue(null)
                            pending[0] = callback
                            val type = params?.acceptTypes?.firstOrNull { it.isNotBlank() }?.takeIf { '/' in it } ?: "*/*"
                            return runCatching { picker.launch(type); true }.getOrElse { pending[0] = null; false }
                        }
                    }
                    if (state.nightMode) setBackgroundColor(android.graphics.Color.BLACK)
                    // Stacks and pictures go to the phone's Downloads folder.
                    setDownloadListener { url, _, disposition, mime, _ ->
                        runCatching {
                            val name = URLUtil.guessFileName(url, disposition, mime)
                            val req = DownloadManager.Request(Uri.parse(url))
                                .addRequestHeader("X-FitsMate-Key", state.serverKey)
                                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "FitsMate/$name")
                            (ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
                            Toast.makeText(ctx, "Downloading $name to Downloads/FitsMate", Toast.LENGTH_SHORT).show()
                        }.onFailure { Toast.makeText(ctx, "Download failed: ${it.message}", Toast.LENGTH_LONG).show() }
                    }
                    // Share a picture from the page: the PC's file is fetched (with the pass code) and handed to Android's share sheet.
                    addJavascriptInterface(PictureSharer(ctx, base, state.serverKey), "FitsMate")
                    loadUrl("$base/" + state.serverHash)
                    web = this
                }
            },
            onRelease = { if (web === it) web = null; it.destroy() },
        )
    }
}

/**
 * Instead of the page while the PC is checked, or when it can't be reached: what's happening, why
 * it failed and what to check, with Retry and Connection settings (the PC's address and pass code).
 */
@Composable
private fun ArchiveStatus(state: UiState, vm: ScopeViewModel, base: String) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        when (val c = state.archiveConn) {
            ArchiveConn.Connecting -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    CircularProgressIndicator()
                    Text("Connecting to FitsMate at $base…", style = MaterialTheme.typography.bodyLarge)
                }
                Text("This takes a few seconds over Tailscale. If the PC doesn't answer, you'll see why here.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.cancelServer() }) { Text("Cancel") }
                    OutlinedButton(onClick = { vm.openConnectionSettings() }) { Text("Connection settings") }
                }
            }
            is ArchiveConn.Failed -> {
                Text("Can't reach the Star Archive", style = MaterialTheme.typography.headlineSmall)
                Text(c.message, style = MaterialTheme.typography.bodyMedium)
                Text("Address: $base", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.openServer() }) { Text("Retry") }
                    OutlinedButton(onClick = { vm.openConnectionSettings() }) { Text("Connection settings") }
                }
                Text("Connection settings has the PC's address and pass code. On the PC, FitsMate shows both under Star Archive server.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ArchiveConn.Open -> Unit
        }
    }
}

/**
 * `FitsMate.share(url, name)` and `FitsMate.open(url, name)` for the Star Archive page: the PC's
 * file is fetched (with the pass code) and handed to Android's share sheet, or to "Open with" so a
 * FITS stack opens in another processing app. Only files from the PC's own address.
 */
private class PictureSharer(private val ctx: Context, private val base: String, private val key: String) {
    @android.webkit.JavascriptInterface
    fun share(url: String, name: String) = fetch(url, name) { out ->
        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "app.fitsmate.files", out)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = app.fitsmate.data.PhoneDownloads.shareType(out.name)
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(android.content.Intent.createChooser(send, "Share ${out.name}").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @android.webkit.JavascriptInterface
    fun open(url: String, name: String) = fetch(url, name) { out -> app.fitsmate.data.PhoneDownloads.openWith(ctx, out) }

    private fun fetch(url: String, name: String, then: (java.io.File) -> Unit) {
        if (!url.startsWith("$base/")) return
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        main.post { Toast.makeText(ctx, "Fetching $name from the PC…", Toast.LENGTH_SHORT).show() }
        Thread {
            runCatching {
                val dir = java.io.File(ctx.cacheDir, "share").apply { mkdirs() }
                val safe = name.replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "picture.jpg" }
                val out = java.io.File(dir, safe)
                val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                conn.setRequestProperty("X-FitsMate-Key", key)
                conn.connectTimeout = 10_000; conn.readTimeout = 60_000
                try {
                    if (conn.responseCode != 200) throw java.io.IOException("the PC answered ${conn.responseCode}")
                    conn.inputStream.use { i -> out.outputStream().use { o -> i.copyTo(o, 1 shl 18) } }
                } finally { conn.disconnect() }
                main.post { runCatching { then(out) }.onFailure { e -> Toast.makeText(ctx, "Could not open: ${e.message}", Toast.LENGTH_LONG).show() } }
            }.onFailure { e -> main.post { Toast.makeText(ctx, "Could not fetch $name: ${e.message}", Toast.LENGTH_LONG).show() } }
        }.start()
    }
}
