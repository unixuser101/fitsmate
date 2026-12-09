package app.fitsmate.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
fun FitsMateApp(vm: ScopeViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    // Google's consent screen, for Drive copies and for "Upload now".
    val consent by vm.driveConsent.collectAsStateWithLifecycle()
    val consentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        vm.onDriveConsent(r.data)
    }
    LaunchedEffect(consent) {
        consent?.let { consentLauncher.launch(IntentSenderRequest.Builder(it.intentSender).build()) }
    }
    // Single FITS files from the phone or a USB drive. "*/*" because Android rarely knows the
    // FITS type, and a narrower filter greys the files out in the picker.
    val openFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> vm.openFiles(uris) }
    FitsMateTheme(night = state.nightMode) {
        Surface(Modifier.fillMaxSize()) {
            BackHandler(enabled = state.screen != Screen.Connect) { vm.back() }
            // The bottom bar, except on the full-screen picture viewers.
            val bar = state.screen !is Screen.Review && state.screen !is Screen.Preview && state.screen !is Screen.Files
            Column(Modifier.fillMaxSize()) {
              Box(Modifier.weight(1f).fillMaxWidth().then(if (bar) Modifier.consumeWindowInsets(WindowInsets.navigationBars) else Modifier)) {
                when (val s = state.screen) {
                    Screen.Connect -> ConnectScreen(state, vm)
                    Screen.StackHome -> StackHomeScreen(state, vm) { openFiles.launch(arrayOf("*/*")) }
                    Screen.Settings -> SettingsScreen(state, vm)
                    Screen.Sessions -> SessionsScreen(state, vm)
                    is Screen.SessionDetail -> SessionDetailScreen(s.session, state, vm)
                    is Screen.Preview -> PreviewScreen(s.session, s.entry, vm)
                    is Screen.Review -> ReviewScreen(s.session, s.index, state, vm)
                    is Screen.Stack -> StackScreen(s.session, state, vm)
                    is Screen.Files -> FileViewerScreen(s.files, s.index, vm) { openFiles.launch(arrayOf("*/*")) }
                    Screen.Server -> ServerScreen(state, vm)
                }
              }
              if (bar) FitsMateBottomBar(state, vm)
            }
            state.notice?.let { msg ->
                AlertDialog(
                    onDismissRequest = vm::dismissNotice,
                    confirmButton = { TextButton(onClick = vm::dismissNotice) { Text("OK") } },
                    text = { Text(msg) },
                )
            }
            state.error?.let { msg ->
                AlertDialog(
                    onDismissRequest = vm::dismissError,
                    confirmButton = { TextButton(onClick = vm::dismissError) { Text("OK") } },
                    title = { Text("Something went wrong") },
                    text = { Text(msg) },
                )
            }
        }
    }
}
