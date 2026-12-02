package app.fitsmate.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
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
    FitsMateTheme(night = state.nightMode) {
        Surface(Modifier.fillMaxSize()) {
            BackHandler(enabled = state.screen != Screen.Connect) { vm.back() }
            Box(Modifier.fillMaxSize()) {
                when (val s = state.screen) {
                    Screen.Connect -> ConnectScreen(state, vm)
                    Screen.Sessions -> SessionsScreen(state, vm)
                    is Screen.SessionDetail -> SessionDetailScreen(s.session, state, vm)
                    is Screen.Preview -> PreviewScreen(s.session, s.entry, vm)
                }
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
