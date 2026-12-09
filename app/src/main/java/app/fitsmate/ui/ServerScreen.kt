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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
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
    BackHandler { val w = web; if (w != null && w.canGoBack()) w.goBack() else vm.back() }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        TopAppBar(
            title = { Text("Star Archive on PC") },
            navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = { IconButton(onClick = { web?.reload() }) { Icon(Icons.Filled.Refresh, "Reload") } },
        )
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
                    webViewClient = WebViewClient()
                    webChromeClient = WebChromeClient()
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
                    loadUrl("$base/")
                    web = this
                }
            },
            onRelease = { it.destroy() },
        )
    }
}
